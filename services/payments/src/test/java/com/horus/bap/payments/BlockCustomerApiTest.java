package com.horus.bap.payments;

import static com.atlassian.oai.validator.mockmvc.OpenApiValidationMatchers.openApi;
import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.Mockito.when;
import static org.springframework.security.test.web.servlet.request.SecurityMockMvcRequestPostProcessors.jwt;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.header;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import com.horus.bap.payments.application.port.out.CustomerDirectory;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.concurrent.CompletableFuture;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.test.context.TestConfiguration;
import org.springframework.boot.test.system.CapturedOutput;
import org.springframework.boot.test.system.OutputCaptureExtension;
import org.springframework.boot.webmvc.test.autoconfigure.AutoConfigureMockMvc;
import org.springframework.context.annotation.Bean;
import org.springframework.http.MediaType;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.security.core.authority.SimpleGrantedAuthority;
import org.springframework.security.oauth2.jwt.JwtDecoder;
import org.springframework.test.context.DynamicPropertyRegistry;
import org.springframework.test.context.DynamicPropertySource;
import org.springframework.test.context.bean.override.mockito.MockitoBean;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.ResultActions;
import org.springframework.test.web.servlet.request.RequestPostProcessor;
import org.testcontainers.postgresql.PostgreSQLContainer;

/**
 * An operator blocks one customer's payments (#666, D-150, D-151). Aisha (maker) looks up C-1001, Tan Wei Ming, and asks for the block;
 * Daniel (checker) approves it and lifts it. Mei only views, and may do neither.
 */
@SpringBootTest(properties = {"horus.events.relay-enabled=false", "spring.kafka.admin.fail-fast=false"})
@AutoConfigureMockMvc
@ExtendWith(OutputCaptureExtension.class)
class BlockCustomerApiTest {

    static final PostgreSQLContainer POSTGRES = new PostgreSQLContainer("postgres:17-alpine");

    static {
        POSTGRES.start();
    }

    @DynamicPropertySource
    static void props(DynamicPropertyRegistry r) {
        r.add("spring.datasource.url", () -> POSTGRES.getJdbcUrl() + "&currentSchema=payments");
        r.add("spring.datasource.username", POSTGRES::getUsername);
        r.add("spring.datasource.password", POSTGRES::getPassword);
    }

    @TestConfiguration
    static class Security {
        @Bean
        JwtDecoder jwtDecoder() {
            return token -> {
                throw new IllegalStateException("tests use the jwt() post processor");
            };
        }
    }

    static final String SPEC = "api/openapi.yaml";
    static final String BLOCKS = "/api/v1/payment-blocks";
    static final RequestPostProcessor AISHA = person("bank-a", "op-aisha", "Aisha Tan", "payments-ops-maker");
    static final RequestPostProcessor DANIEL = person("bank-a", "op-daniel", "Daniel Lim", "payments-ops-checker");
    static final RequestPostProcessor MEI = OperatorTokens.viewer("bank-a", "op-mei");
    static final RequestPostProcessor OTHER_BANK = person("bank-b", "op-other", "Other Person", "payments-ops-maker");
    static final RequestPostProcessor OTHER_BANK_CHECKER = person("bank-b", "op-other2", "Other Checker", "payments-ops-checker");

    @Autowired MockMvc mvc;
    @Autowired JdbcClient jdbc;
    @MockitoBean CustomerDirectory customers;

    static RequestPostProcessor person(String tenant, String subject, String name, String role) {
        return person(tenant, subject, name, role, List.of("NONE"));
    }

    /** {@code linked}: the customer numbers this person holds as a customer; {@code null} for a token that does not say. */
    static RequestPostProcessor person(String tenant, String subject, String name, String role, List<String> linked) {
        return jwt().jwt(j -> {
            j.claim("tenant_id", tenant).subject(subject).claim("azp", "payments-operator").claim("name", name)
                .claim("preferred_username", subject).claim("realm_access", Map.of("roles", List.of("payments-operator", role)));
            if (linked != null) {
                j.claim("linked_customer_id", linked);
            }
        })
            .authorities(new SimpleGrantedAuthority("SCOPE_payments:operator"));
    }

    @BeforeEach
    void clean() {
        jdbc.sql("ALTER TABLE pay_control_audit DISABLE TRIGGER pay_control_audit_no_truncate").update();
        jdbc.sql("ALTER TABLE pay_customer_lookup_audit DISABLE TRIGGER pay_customer_lookup_audit_no_truncate").update();
        jdbc.sql("TRUNCATE pay_payment_block, pay_control_audit, pay_customer_lookup_audit, pay_idempotency, pay_outbox").update();
        jdbc.sql("ALTER TABLE pay_control_audit ENABLE TRIGGER pay_control_audit_no_truncate").update();
        jdbc.sql("ALTER TABLE pay_customer_lookup_audit ENABLE TRIGGER pay_customer_lookup_audit_no_truncate").update();
        when(customers.findHolderName("bank-a", "C-1001")).thenReturn(Optional.of("Tan Wei Ming"));
        when(customers.findHolderName("bank-a", "C-9999")).thenReturn(Optional.empty());
        when(customers.findHolderName("bank-a", "C-1003")).thenThrow(new CustomerDirectory.Unavailable("down", null));
        when(customers.findHolderName("bank-b", "C-1001")).thenReturn(Optional.empty());
    }

    private ResultActions find(RequestPostProcessor who, String partyId) throws Exception {
        return mvc.perform(get(BLOCKS + "/customers/" + partyId).with(who)).andExpect(openApi().isValid(SPEC));
    }

    private ResultActions block(RequestPostProcessor who, String partyId, String key, String body) throws Exception {
        return mvc.perform(post(BLOCKS + "/customers/" + partyId + ":block").with(who).header("Idempotency-Key", key)
            .contentType(MediaType.APPLICATION_JSON).content(body)).andExpect(openApi().isValid(SPEC));
    }

    private ResultActions decide(RequestPostProcessor who, String id, String op, int version, String key, String body) throws Exception {
        var request = post(BLOCKS + "/" + id + ":" + op).with(who).header("Idempotency-Key", key).header("If-Match", "\"" + version + "\"");
        return mvc.perform(body == null ? request : request.contentType(MediaType.APPLICATION_JSON).content(body));
    }

    private static String idOf(ResultActions a) throws Exception {
        return com.jayway.jsonpath.JsonPath.read(a.andReturn().getResponse().getContentAsString(), "$.blockId");
    }

    private static String asks(String type) {
        return "{" + (type == null ? "" : "\"paymentType\":\"" + type + "\",") + "\"reason\":\"Scam alert\",\"lapseAfterSeconds\":600}";
    }

    private int rows(String table) {
        return jdbc.sql("SELECT count(*) FROM " + table).query(Integer.class).single();
    }

    @Test
    void aMakerFindsACustomerByNumberAndEachLookupIsAuditedWithoutAName(CapturedOutput out) throws Exception {
        find(AISHA, "C-1001").andExpect(status().isOk()).andExpect(jsonPath("$.partyId").value("C-1001"))
            .andExpect(jsonPath("$.nameMasked").value("Tan W*** M***"));
        find(AISHA, "C-9999").andExpect(status().isNotFound()).andExpect(jsonPath("$.code").value("CUSTOMER_NOT_FOUND"));
        find(AISHA, "C-1003").andExpect(status().isServiceUnavailable()).andExpect(jsonPath("$.code").value("CUSTOMER_UNAVAILABLE"));

        assertThat(jdbc.sql("SELECT tenant_id || ' ' || actor || ' ' || party_id || ' ' || outcome FROM pay_customer_lookup_audit ORDER BY audit_id")
            .query(String.class).list()).containsExactlyInAnyOrder("bank-a op-aisha C-1001 FOUND", "bank-a op-aisha C-9999 NOT_FOUND",
                "bank-a op-aisha C-1003 UNAVAILABLE");
        assertThat(out.getAll()).doesNotContain("Wei Ming");
        assertThatThrownBy(() -> jdbc.sql("DELETE FROM pay_customer_lookup_audit").update()).hasMessageContaining("append-only");
        assertThatThrownBy(() -> jdbc.sql("UPDATE pay_customer_lookup_audit SET actor = 'x'").update()).hasMessageContaining("append-only");
    }

    @Test
    void somethingThatIsNotACustomerNumberIsRefusedBeforeAnyLookup() throws Exception {
        mvc.perform(get(BLOCKS + "/customers/C 1001").with(AISHA)).andExpect(status().isUnprocessableEntity())
            .andExpect(jsonPath("$.code").value("VALIDATION_FAILED"));
        assertThat(rows("pay_customer_lookup_audit")).isZero();
    }

    @Test
    void onlyAMakerFindsAndBlocksACustomer() throws Exception {
        for (RequestPostProcessor who : List.of(DANIEL, MEI, OperatorTokens.service("bank-a"), OperatorTokens.customer("bank-a", "C-1001"),
                OperatorTokens.noRole("bank-a", "op-x"))) {
            find(who, "C-1001").andExpect(status().isForbidden());
            block(who, "C-1001", "k-1", asks(null)).andExpect(status().isForbidden());
        }
        assertThat(rows("pay_payment_block")).isZero();
        assertThat(rows("pay_customer_lookup_audit")).isZero();
    }

    @Test
    void theBlockCarriesTheNamesOfTheCustomerAndOfEachOperator() throws Exception {
        String id = idOf(block(AISHA, "C-1001", "k-1", asks("SG_P2P")).andExpect(status().isCreated())
            .andExpect(header().string("ETag", "\"1\"")).andExpect(jsonPath("$.status").value("PENDING_APPROVAL"))
            .andExpect(jsonPath("$.partyId").value("C-1001")).andExpect(jsonPath("$.partyNameMasked").value("Tan W*** M***"))
            .andExpect(jsonPath("$.createdBy").value("op-aisha")).andExpect(jsonPath("$.createdByName").value("Aisha Tan"))
            .andExpect(jsonPath("$.approvedByName").doesNotExist()));
        decide(DANIEL, id, "approve", 1, "a-1", null).andExpect(status().isOk()).andExpect(openApi().isValid(SPEC))
            .andExpect(jsonPath("$.approvedByName").value("Daniel Lim"));
        decide(DANIEL, id, "lift", 2, "l-1", "{\"reason\":\"Customer verified\"}").andExpect(status().isOk()).andExpect(openApi().isValid(SPEC))
            .andExpect(jsonPath("$.status").value("LIFTED")).andExpect(jsonPath("$.liftedReason").value("Customer verified"));
        mvc.perform(get(BLOCKS + "/" + id).with(DANIEL)).andExpect(status().isOk()).andExpect(openApi().isValid(SPEC))
            .andExpect(jsonPath("$.partyNameMasked").value("Tan W*** M***")).andExpect(jsonPath("$.createdByName").value("Aisha Tan"))
            .andExpect(jsonPath("$.approvedByName").value("Daniel Lim")).andExpect(jsonPath("$.liftedByName").value("Daniel Lim"));

        assertThat(jdbc.sql("SELECT reason FROM pay_control_audit WHERE actor = 'op-daniel' AND action LIKE '%LIFT%'").query(String.class).single())
            .contains("Customer verified");
        // Names are for the operator's screen: no event carries one.
        assertThat(jdbc.sql("SELECT string_agg(o::text, ' ') FROM pay_outbox o").query(String.class).single())
            .doesNotContain("Aisha Tan").doesNotContain("Daniel Lim").doesNotContain("Tan W***");
    }

    @Test
    void anOperatorWithoutANameInTheTokenIsShownByUsername() throws Exception {
        block(OperatorTokens.maker("bank-a", "op-linh"), "C-1001", "k-1", asks(null)).andExpect(status().isCreated())
            .andExpect(jsonPath("$.createdByName").value("op-linh"));
    }

    @Test
    void anUnknownCustomerNumberIsRefusedAndNothingIsSaved() throws Exception {
        block(AISHA, "C-9999", "k-1", asks(null)).andExpect(status().isUnprocessableEntity())
            .andExpect(jsonPath("$.code").value("CUSTOMER_NOT_FOUND"));
        assertThat(rows("pay_payment_block")).isZero();
        assertThat(rows("pay_outbox")).isZero();
    }

    @Test
    void whenTheCustomerServiceIsDownTheBlockStillStartsWithoutAName() throws Exception {
        block(AISHA, "C-1003", "k-1", asks(null)).andExpect(status().isCreated()).andExpect(jsonPath("$.partyId").value("C-1003"))
            .andExpect(jsonPath("$.partyNameMasked").doesNotExist());
    }

    @Test
    void theSameKeyGivesTheSameBlockOnBothRoutesAndAChangedRequestIsRefused() throws Exception {
        String first = idOf(block(AISHA, "C-1001", "k-1", asks("SG_P2P")).andExpect(status().isCreated()));
        // The customer service has gone down since: the repeat still gets the first answer.
        when(customers.findHolderName("bank-a", "C-1001")).thenThrow(new CustomerDirectory.Unavailable("down", null));
        Thread.sleep(5);
        block(AISHA, "C-1001", "k-1", asks("SG_P2P")).andExpect(status().isOk()).andExpect(header().string("Idempotency-Replayed", "true"))
            .andExpect(jsonPath("$.blockId").value(first)).andExpect(jsonPath("$.partyNameMasked").value("Tan W*** M***"));
        block(AISHA, "C-1001", "k-1", asks("SG_FAST_ACCOUNT")).andExpect(status().isUnprocessableEntity())
            .andExpect(jsonPath("$.code").value("IDEMPOTENCY_KEY_REUSE_MISMATCH"));

        // The older route put the lapse time of the clock in the fingerprint, so an honest repeat was refused.
        for (String body : List.of("{\"partyId\":\"C-1002\",\"reason\":\"Scam alert\"}",
                "{\"partyId\":\"C-1002\",\"reason\":\"Scam alert\",\"lapseAfterSeconds\":600}")) {
            String key = "old-" + body.length();
            String id = idOf(old(key, body).andExpect(status().isCreated()));
            Thread.sleep(5);
            old(key, body).andExpect(status().isOk()).andExpect(jsonPath("$.blockId").value(id));
        }
        assertThat(rows("pay_payment_block")).isEqualTo(3);
    }

    private ResultActions old(String key, String body) throws Exception {
        return mvc.perform(post(BLOCKS).with(AISHA).header("Idempotency-Key", key).contentType(MediaType.APPLICATION_JSON).content(body))
            .andExpect(openApi().isValid(SPEC));
    }

    @Test
    void aSecondBlockThatWouldStopNothingMoreIsRefused() throws Exception {
        String p2p = idOf(block(AISHA, "C-1001", "k-1", asks("SG_P2P")).andExpect(status().isCreated()));
        block(AISHA, "C-1001", "k-2", asks("SG_P2P")).andExpect(status().isConflict())
            .andExpect(jsonPath("$.code").value("BLOCK_ALREADY_IN_FORCE"));
        // Another type, and then every type, each stop something more.
        block(AISHA, "C-1001", "k-3", asks("SG_FAST_ACCOUNT")).andExpect(status().isCreated());
        String all = idOf(block(AISHA, "C-1001", "k-4", asks(null)).andExpect(status().isCreated()));
        block(AISHA, "C-1001", "k-5", asks("SG_SWIFT_OUT")).andExpect(status().isConflict());
        block(AISHA, "C-1001", "k-6", asks(null)).andExpect(status().isConflict());

        // Once lifted, a block no longer counts.
        for (String id : List.of(p2p, all)) {
            decide(DANIEL, id, "lift", 1, "l-" + id, "{\"reason\":\"Customer verified\"}").andExpect(status().isOk());
        }
        block(AISHA, "C-1001", "k-7", asks("SG_P2P")).andExpect(status().isCreated());
    }

    @Test
    void aWaitingBlockThatEndsSoonerDoesNotRefuseItsReplacementButAnApprovedOneAlwaysDoes() throws Exception {
        String brief = idOf(block(AISHA, "C-1001", "k-1", "{\"reason\":\"Scam alert\",\"lapseAfterSeconds\":60}").andExpect(status().isCreated()));
        block(AISHA, "C-1001", "k-2", asks(null)).andExpect(status().isCreated());
        // The long one covers a shorter request.
        block(AISHA, "C-1001", "k-3", "{\"reason\":\"Scam alert\",\"lapseAfterSeconds\":600}").andExpect(status().isConflict());
        assertThat(rows("pay_payment_block")).isEqualTo(2);

        when(customers.findHolderName("bank-a", "C-1002")).thenReturn(Optional.of("Lee Hui Min"));
        String approved = idOf(block(AISHA, "C-1002", "k-4", "{\"reason\":\"Scam alert\",\"lapseAfterSeconds\":60}")
            .andExpect(status().isCreated()));
        decide(DANIEL, approved, "approve", 1, "a-1", null).andExpect(status().isOk());
        block(AISHA, "C-1002", "k-5", asks(null)).andExpect(status().isConflict()).andExpect(jsonPath("$.code").value("BLOCK_ALREADY_IN_FORCE"));
        assertThat(brief).isNotEqualTo(approved);
    }

    /** Blocks saved before the 24-hour limit keep their end time, and one on every customer can still be decided. */
    @Test
    void aBlockFromAnEarlierReleaseKeepsItsEndAndIsReadApprovedAndLifted() throws Exception {
        for (String partyId : new String[] {null, "C-1001"}) {
            String id = partyId == null ? "blk_00000000000000000000000ALL" : "blk_00000000000000000000000ONE";
            jdbc.sql("INSERT INTO pay_payment_block (tenant_id, block_id, party_id, status, reason, created_by, created_at, expires_at) "
                + "VALUES ('bank-a', ?, ?, 'PENDING_APPROVAL', 'Hub incident', 'op-aisha', now() - interval '2 days', now() + interval '20 days')")
                .params(java.util.Arrays.asList(id, partyId)).update();
            mvc.perform(get(BLOCKS + "/" + id).with(DANIEL)).andExpect(status().isOk()).andExpect(openApi().isValid(SPEC))
                .andExpect(jsonPath("$.status").value("PENDING_APPROVAL"));
            decide(DANIEL, id, "approve", 1, "a-" + id, null).andExpect(status().isOk()).andExpect(jsonPath("$.status").value("APPROVED"));
            assertThat(jdbc.sql("SELECT expires_at > now() + interval '19 days' FROM pay_payment_block WHERE block_id = ?").param(id)
                .query(Boolean.class).single()).isTrue();
            decide(DANIEL, id, "lift", 2, "l-" + id, "{\"reason\":\"Hub is back\"}").andExpect(status().isOk())
                .andExpect(jsonPath("$.status").value("LIFTED"));
        }
    }

    @Test
    void twoRequestsAtOnceForTheSameCustomerMakeOneBlock() throws Exception {
        List<CompletableFuture<Integer>> calls = List.of("p-1", "p-2", "p-3", "p-4").stream().map(k -> CompletableFuture.supplyAsync(() -> {
            try {
                return block(AISHA, "C-1001", k, asks(null)).andReturn().getResponse().getStatus();
            } catch (Exception e) {
                throw new IllegalStateException(e);
            }
        })).toList();
        assertThat(calls.stream().map(CompletableFuture::join).toList()).containsExactlyInAnyOrder(201, 409, 409, 409);
        assertThat(rows("pay_payment_block")).isEqualTo(1);
    }

    @Test
    void onlyACheckerApprovesAndLiftsAndNeverTheirOwnApproval() throws Exception {
        String id = idOf(block(AISHA, "C-1001", "k-1", asks(null)).andExpect(status().isCreated()));
        for (RequestPostProcessor who : List.of(AISHA, MEI)) {
            decide(who, id, "approve", 1, "a-1", null).andExpect(status().isForbidden()).andExpect(jsonPath("$.code").value("FORBIDDEN"));
            decide(who, id, "lift", 1, "l-1", "{\"reason\":\"x\"}").andExpect(status().isForbidden());
        }
        assertThat(jdbc.sql("SELECT status FROM pay_payment_block").query(String.class).single()).isEqualTo("PENDING_APPROVAL");

        // A checker may still ask through the older route, and then somebody else approves.
        String own = idOf(mvc.perform(post(BLOCKS).with(DANIEL).header("Idempotency-Key", "o-1").contentType(MediaType.APPLICATION_JSON)
            .content("{\"partyId\":\"C-1002\",\"reason\":\"Scam alert\"}")).andExpect(status().isCreated()));
        decide(DANIEL, own, "approve", 1, "o-a", null).andExpect(status().isUnprocessableEntity())
            .andExpect(jsonPath("$.code").value("FOUR_EYES_REQUIRED"));
    }

    @Test
    void aLiftWithoutAReasonIsRefusedAndTheBlockStays() throws Exception {
        String id = idOf(block(AISHA, "C-1001", "k-1", asks(null)).andExpect(status().isCreated()));
        for (String body : List.of("{}", "{\"reason\":\"  \"}", "{\"reason\":\"" + "x".repeat(201) + "\"}")) {
            decide(DANIEL, id, "lift", 1, "l-1", body).andExpect(status().isUnprocessableEntity())
                .andExpect(jsonPath("$.code").value("VALIDATION_FAILED"));
        }
        assertThat(jdbc.sql("SELECT status FROM pay_payment_block").query(String.class).single()).isEqualTo("PENDING_APPROVAL");
    }

    @Test
    void theListIsFilteredByStatusAndAViewerDoesNotReadIt() throws Exception {
        String id = idOf(block(AISHA, "C-1001", "k-1", asks("SG_P2P")).andExpect(status().isCreated()));
        block(AISHA, "C-1001", "k-2", asks("SG_FAST_ACCOUNT")).andExpect(status().isCreated());
        decide(DANIEL, id, "approve", 1, "a-1", null).andExpect(status().isOk());

        // Without the contract check: its validator cannot read a list in a query. The same answer is checked where nothing is filtered.
        mvc.perform(get(BLOCKS + "?status=PENDING_APPROVAL").with(AISHA)).andExpect(status().isOk())
            .andExpect(jsonPath("$.data.length()").value(1)).andExpect(jsonPath("$.data[0].status").value("PENDING_APPROVAL"));
        mvc.perform(get(BLOCKS + "?status=PENDING_APPROVAL,APPROVED").with(DANIEL)).andExpect(jsonPath("$.data.length()").value(2));
        mvc.perform(get(BLOCKS).with(DANIEL)).andExpect(openApi().isValid(SPEC)).andExpect(jsonPath("$.data.length()").value(2));
        mvc.perform(get(BLOCKS).with(MEI)).andExpect(status().isForbidden());
        mvc.perform(get(BLOCKS + "/" + id).with(MEI)).andExpect(status().isForbidden());
    }

    @Test
    void anotherBankSeesNeitherTheCustomerNorTheBlock() throws Exception {
        String id = idOf(block(AISHA, "C-1001", "k-1", asks(null)).andExpect(status().isCreated()));
        find(OTHER_BANK, "C-1001").andExpect(status().isNotFound());
        mvc.perform(get(BLOCKS + "/" + id).with(OTHER_BANK)).andExpect(status().isNotFound());
        mvc.perform(get(BLOCKS).with(OTHER_BANK)).andExpect(jsonPath("$.data.length()").value(0));
        decide(OTHER_BANK_CHECKER, id, "lift", 1, "l-1", "{\"reason\":\"x\"}").andExpect(status().isNotFound());
        // The first bank's block does not count as a duplicate in the second.
        when(customers.findHolderName("bank-b", "C-1001")).thenReturn(Optional.of("Lee Hui Min"));
        block(OTHER_BANK, "C-1001", "k-1", asks(null)).andExpect(status().isCreated()).andExpect(jsonPath("$.partyNameMasked").value("Lee H*** M***"));
        assertThat(jdbc.sql("SELECT DISTINCT tenant_id FROM pay_customer_lookup_audit ORDER BY 1").query(String.class).list())
            .containsExactly("bank-a", "bank-b");
    }

    /** One limit for both ways to give the end time, on both routes: later than now and at most the bank's 24 hours away. */
    @Test
    void theEndTimeOfABlockIsLaterThanNowAndAtMostTwentyFourHoursAway() throws Exception {
        java.time.Instant now = jdbc.sql("SELECT clock_timestamp()").query(java.sql.Timestamp.class).single().toInstant();
        long limit = java.time.Duration.ofHours(24).toSeconds();
        List<String> refused = List.of("\"lapseAfterSeconds\":0", "\"lapseAfterSeconds\":-1", "\"lapseAfterSeconds\":" + (limit + 1),
            "\"expiresAt\":\"" + now.minusSeconds(1) + "\"", "\"expiresAt\":\"" + now.plusSeconds(limit + 600) + "\"",
            "\"expiresAt\":\"2099-01-01T00:00:00Z\"",
            // Both at once, each fine alone.
            "\"expiresAt\":\"" + now.plusSeconds(600) + "\",\"lapseAfterSeconds\":600");
        int n = 0;
        for (String end : refused) {
            // A value outside the contract's own bounds is sent on purpose, so the contract check of the request is left out.
            mvc.perform(post(BLOCKS).with(AISHA).header("Idempotency-Key", "old-" + n++).contentType(MediaType.APPLICATION_JSON)
                .content("{\"partyId\":\"C-1001\",\"reason\":\"Scam alert\"," + end + "}")).andExpect(status().isUnprocessableEntity())
                .andExpect(jsonPath("$.code").value("VALIDATION_FAILED"));
            if (end.contains("lapse")) {
                mvc.perform(post(BLOCKS + "/customers/C-1001:block").with(AISHA).header("Idempotency-Key", "new-" + n++)
                    .contentType(MediaType.APPLICATION_JSON).content("{\"reason\":\"Scam alert\"," + end + "}"))
                    .andExpect(status().isUnprocessableEntity()).andExpect(jsonPath("$.code").value("VALIDATION_FAILED"));
            }
        }
        assertThat(rows("pay_payment_block")).isZero();
        assertThat(rows("pay_customer_lookup_audit")).isZero(); // refused before the customer was looked up

        // Nothing asked for is the bank's 24 hours. The longest time is allowed both ways, and the customer route has no field for an end time.
        old("ok-1", "{\"partyId\":\"C-1002\",\"reason\":\"Scam alert\",\"lapseAfterSeconds\":" + limit + "}").andExpect(status().isCreated());
        old("ok-2", "{\"partyId\":\"C-1002\",\"reason\":\"Scam alert\",\"expiresAt\":\"" + now.plusSeconds(limit) + "\"}")
            .andExpect(status().isCreated());
        block(AISHA, "C-1001", "ok-3", "{\"paymentType\":\"SG_P2P\",\"reason\":\"Scam alert\",\"lapseAfterSeconds\":" + limit + "}")
            .andExpect(status().isCreated());
        old("ok-5", "{\"partyId\":\"C-1002\",\"reason\":\"Scam alert\"}").andExpect(status().isCreated());
        assertThat(jdbc.sql("SELECT count(*) FROM pay_payment_block WHERE expires_at = created_at + interval '24 hours'").query(Integer.class)
            .single()).isEqualTo(3);
        mvc.perform(post(BLOCKS + "/customers/C-1001:block").with(AISHA).header("Idempotency-Key", "ok-4").contentType(MediaType.APPLICATION_JSON)
            .content("{\"paymentType\":\"SG_FAST_ACCOUNT\",\"reason\":\"Scam alert\",\"expiresAt\":\"2099-01-01T00:00:00Z\"}"))
            .andExpect(status().isUnprocessableEntity());
        assertThat(jdbc.sql("SELECT count(*) FROM pay_payment_block WHERE expires_at > created_at + interval '24 hours'").query(Integer.class)
            .single()).isZero();
    }

    /** Stopping everyone is the two-person switch. A block names one customer; one left out, blank or misspelled blocks nobody. */
    @Test
    void aBlockWithoutOneCustomerIsRefusedAndNothingIsSaved() throws Exception {
        List<String> refused = List.of("", "\"partyId\":\"\",", "\"partyId\":\"  \",", "\"partyId\":null,", "\"partyID\":\"C-1001\",",
            "\"partyId\":\"C 1001\",", "\"partyId\":\"*\",", "\"everyCustomer\":true,", "\"partyId\":\"C-1001\",\"payment_type\":\"SG_P2P\",");
        int n = 0;
        for (String who : refused) {
            mvc.perform(post(BLOCKS).with(AISHA).header("Idempotency-Key", "no-" + n++).contentType(MediaType.APPLICATION_JSON)
                .content("{" + who + "\"reason\":\"Scam alert\"}")).andExpect(status().isUnprocessableEntity())
                .andExpect(jsonPath("$.code").value("VALIDATION_FAILED"));
        }
        mvc.perform(post(BLOCKS + "/customers/C-1001:block").with(AISHA).header("Idempotency-Key", "no-x").contentType(MediaType.APPLICATION_JSON)
            .content("{\"reason\":\"Scam alert\",\"payment_type\":\"SG_P2P\"}")).andExpect(status().isUnprocessableEntity())
            .andExpect(jsonPath("$.code").value("VALIDATION_FAILED"));
        assertThat(rows("pay_payment_block")).isZero();
        assertThat(rows("pay_outbox")).isZero();
    }

    @Test
    void aBlockOfEveryCustomerFromAnEarlierReleaseIsListedAndLifted() throws Exception {
        jdbc.sql("INSERT INTO pay_payment_block (tenant_id, block_id, status, reason, created_by, created_at, expires_at, approved_by, "
            + "approved_at, version) VALUES ('bank-a', 'blk_00000000000000000000000ALL', 'APPROVED', 'Hub incident', 'op-aisha', now(), now() + interval '1 day', "
            + "'op-x', now(), 2)").update();
        mvc.perform(get(BLOCKS).with(DANIEL)).andExpect(status().isOk()).andExpect(openApi().isValid(SPEC))
            .andExpect(jsonPath("$.data[0].blockId").value("blk_00000000000000000000000ALL")).andExpect(jsonPath("$.data[0].partyId").doesNotExist());
        decide(DANIEL, "blk_00000000000000000000000ALL", "lift", 2, "l-1", "{\"reason\":\"Hub is back\"}").andExpect(status().isOk())
            .andExpect(openApi().isValid(SPEC)).andExpect(jsonPath("$.status").value("LIFTED"));
    }

    @Test
    void theCheckerWhoAskedLiftsAWaitingBlockButNotAnApprovedOne() throws Exception {
        String reason = "{\"reason\":\"Customer verified\"}";
        RequestPostProcessor second = person("bank-a", "op-second", "Second Checker", "payments-ops-checker");
        String waiting = idOf(asksAsChecker("w-1", "C-1002").andExpect(status().isCreated()));
        decide(DANIEL, waiting, "lift", 1, "l-1", reason).andExpect(status().isOk()).andExpect(jsonPath("$.status").value("LIFTED"));

        String approved = idOf(asksAsChecker("w-2", "C-1002").andExpect(status().isCreated()));
        decide(second, approved, "approve", 1, "a-2", null).andExpect(status().isOk());
        decide(DANIEL, approved, "lift", 2, "l-2", reason).andExpect(status().isUnprocessableEntity()).andExpect(openApi().isValid(SPEC))
            .andExpect(jsonPath("$.code").value("FOUR_EYES_REQUIRED"));
        assertThat(jdbc.sql("SELECT status FROM pay_payment_block WHERE block_id = ?").param(approved).query(String.class).single())
            .isEqualTo("APPROVED");
        // The approver may.
        decide(second, approved, "lift", 2, "l-3", reason).andExpect(status().isOk()).andExpect(jsonPath("$.liftedByName").value("Second Checker"));
    }

    private ResultActions asksAsChecker(String key, String partyId) throws Exception {
        return mvc.perform(post(BLOCKS).with(DANIEL).header("Idempotency-Key", key).contentType(MediaType.APPLICATION_JSON)
            .content("{\"partyId\":\"" + partyId + "\",\"reason\":\"Scam alert\"}"));
    }

    @Test
    void nobodyApprovesOrLiftsABlockOnTheirOwnAccount() throws Exception {
        String id = idOf(block(AISHA, "C-1001", "k-1", asks(null)).andExpect(status().isCreated()));
        String checker = "payments-ops-checker";
        RequestPostProcessor isTheCustomer = person("bank-a", "op-self", "Own Account", checker, List.of("C-1001"));
        List<RequestPostProcessor> doNotSay = List.of(person("bank-a", "op-old", "No Claim", checker, null),
            person("bank-a", "op-old", "Empty Claim", checker, List.of()));
        for (String op : List.of("approve", "lift")) {
            String body = op.equals("lift") ? "{\"reason\":\"Customer verified\"}" : null;
            decide(isTheCustomer, id, op, 1, "s-" + op, body).andExpect(status().isUnprocessableEntity()).andExpect(openApi().isValid(SPEC))
                .andExpect(jsonPath("$.code").value("FOUR_EYES_REQUIRED"));
            for (RequestPostProcessor who : doNotSay) {
                decide(who, id, op, 1, "n-" + op, body).andExpect(status().isForbidden()).andExpect(openApi().isValid(SPEC))
                    .andExpect(jsonPath("$.code").value("FOUR_EYES_IDENTITY_UNKNOWN"));
            }
        }
        assertThat(jdbc.sql("SELECT status FROM pay_payment_block").query(String.class).single()).isEqualTo("PENDING_APPROVAL");

        // A checker who banks here under another number is a different person from this customer.
        RequestPostProcessor other = person("bank-a", "op-other-customer", "Lee Hui Min", checker, List.of("C-5555"));
        decide(other, id, "approve", 1, "o-1", null).andExpect(status().isOk());
        decide(other, id, "lift", 2, "o-2", "{\"reason\":\"Customer verified\"}").andExpect(status().isOk());
    }

    @Test
    void theControlsOfACustomerDoNotCarryWhatStaffWroteOrWhoTheyAre() throws Exception {
        String id = idOf(block(AISHA, "C-1001", "k-1", asks("SG_P2P")).andExpect(status().isCreated()));
        decide(DANIEL, id, "approve", 1, "a-1", null).andExpect(status().isOk());

        String controls = "/api/v1/payment-controls/C-1001";
        String read = mvc.perform(get(controls).with(OperatorTokens.service("bank-a"))).andExpect(status().isOk())
            .andExpect(openApi().isValid(SPEC)).andExpect(jsonPath("$.blocked").value(true)).andExpect(jsonPath("$.reasonCode").value("PAYMENT_BLOCKED"))
            .andExpect(jsonPath("$.activeBlocks[0].orderPaymentType").value("SG_P2P")).andExpect(jsonPath("$.activeBlocks[0].reason").value(""))
            .andReturn().getResponse().getContentAsString();
        String asked = mvc.perform(post(controls + ":evaluate").with(OperatorTokens.service("bank-a")).contentType(MediaType.APPLICATION_JSON)
            .content("{\"paymentType\":\"SG_P2P\"}")).andExpect(status().isUnprocessableEntity()).andExpect(jsonPath("$.code").value("PAYMENT_BLOCKED"))
            .andReturn().getResponse().getContentAsString();
        for (String answer : List.of(read, asked)) {
            assertThat(answer).doesNotContain("Scam alert").doesNotContain("Aisha").doesNotContain("Daniel").doesNotContain("op-")
                .doesNotContain("Tan W");
        }
    }
}
