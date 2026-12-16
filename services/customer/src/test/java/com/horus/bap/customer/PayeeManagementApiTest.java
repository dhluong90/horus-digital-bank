package com.horus.bap.customer;

import static com.atlassian.oai.validator.mockmvc.OpenApiValidationMatchers.openApi;
import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.springframework.security.test.web.servlet.request.SecurityMockMvcRequestPostProcessors.jwt;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.delete;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.header;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import com.horus.bap.customer.application.port.out.NotificationPort;
import com.horus.bap.customer.application.port.out.PayeeStepUp;
import java.time.Instant;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.test.context.TestConfiguration;
import org.springframework.boot.webmvc.test.autoconfigure.AutoConfigureMockMvc;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Primary;
import org.springframework.http.MediaType;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.security.core.authority.SimpleGrantedAuthority;
import org.springframework.security.oauth2.jwt.JwtDecoder;
import org.springframework.test.context.DynamicPropertyRegistry;
import org.springframework.test.context.DynamicPropertySource;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.request.RequestPostProcessor;
import org.testcontainers.postgresql.PostgreSQLContainer;

/** #294: Satish adds, renames and deletes payees, each with a one-time step-up spent at iam (faked here with iam's replay-by-key rule). */
@SpringBootTest(properties = {"horus.events.relay-enabled=false", "spring.kafka.admin.fail-fast=false", "customer.rescreen.hash-key=test-hash-key-NOT-A-SECRET"})
@AutoConfigureMockMvc
class PayeeManagementApiTest {

    static final PostgreSQLContainer POSTGRES = new PostgreSQLContainer("postgres:17-alpine");

    static {
        POSTGRES.start();
    }

    @DynamicPropertySource
    static void props(DynamicPropertyRegistry r) {
        r.add("spring.datasource.url", () -> POSTGRES.getJdbcUrl() + "&currentSchema=customer");
        r.add("spring.datasource.username", POSTGRES::getUsername);
        r.add("spring.datasource.password", POSTGRES::getPassword);
    }

    record Spend(String key, String token, String action, Map<String, String> binding) {
    }

    /** What iam does for the parts that matter here: a token is good for one key, a repeated key answers the first result. */
    static class FakeIam implements PayeeStepUp {
        final List<Spend> spends = new ArrayList<>();
        boolean down;
        String refuseToken = "bad-token";

        void reset() {
            spends.clear();
            down = false;
        }

        @Override
        public Outcome consume(String tenantId, String customerId, String key, String token, String action, Map<String, String> binding) {
            if (down) {
                throw new Unavailable("iam down", null);
            }
            if (refuseToken.equals(token)) {
                return new Refused("STEP_UP_INVALID");
            }
            if (spends.stream().noneMatch(s -> s.key().equals(key))) {
                spends.add(new Spend(key, token, action, binding));
            }
            return new Consumed("chl-" + Math.abs(key.hashCode()), "PASSKEY", Instant.parse("2026-12-12T01:00:00Z"));
        }
    }

    @TestConfiguration
    static class Fakes {
        @Bean
        JwtDecoder jwtDecoder() {
            return token -> {
                throw new IllegalStateException("tests use jwt() post processor");
            };
        }

        @Bean
        @Primary
        NotificationPort notifier() {
            return (key, command) -> new NotificationPort.NotificationReceipt("NTF-1", "SENT", Instant.parse("2026-12-01T09:00:00Z"));
        }

        @Bean
        @Primary
        FakeIam fakeIam() {
            return new FakeIam();
        }
    }

    @Autowired MockMvc mvc;
    @Autowired JdbcClient jdbc;
    @Autowired FakeIam iam;

    static final String P = "/api/v1/parties/C-1001/payees";
    static final String SEEDED = "pye_01JD0000000000000000000001";

    @BeforeEach
    void reset() {
        iam.reset();
        jdbc.sql("TRUNCATE cus_payee, cus_payee_audit, cus_party, cus_idempotency, cus_outbox CASCADE").update();
        jdbc.sql("""
                INSERT INTO cus_party (tenant_id, party_id, full_name, status, kyc_state, segment, restricted, channel)
                VALUES ('bank-a', 'C-1001', 'Satish Kumar', 'ACTIVE', 'CURRENT', 'PRESTIGE', false, 'PWA'),
                       ('bank-a', 'C-1002', 'Mei Lin', 'ACTIVE', 'CURRENT', 'RETAIL', false, 'PWA'),
                       ('bank-b', 'C-1001', 'Other Tenant Party', 'ACTIVE', 'CURRENT', 'RETAIL', false, 'API')
                """).update();
        jdbc.sql("""
                INSERT INTO cus_payee (tenant_id, payee_id, party_id, name, account_id, bank_code, third_party, added_at, target_key)
                VALUES ('bank-a', 'pye_01JD0000000000000000000001', 'C-1001', 'Rohan Nair', '100-300001-5', 'HORUSSGSG', true, now(), 'HORUSSGSG:100-300001-5'),
                       ('bank-a', 'pye_01JD0000000000000000000009', 'C-1002', 'Mei Lin Savings', '100-400001-1', 'HORUSSGSG', true, now(), 'HORUSSGSG:100-400001-1')
                """).update();
    }

    /** payments-svc's token: read plus the one first-payment scope, no customer.write. */
    static RequestPostProcessor paymentsFor(String tenant, String customer) {
        RequestPostProcessor token = jwt().jwt(j -> j.claim("tenant_id", tenant)).authorities(
                new SimpleGrantedAuthority("SCOPE_svc:customer.payee.first-payment"), new SimpleGrantedAuthority("SCOPE_svc:on-behalf"));
        return request -> {
            request.addHeader("X-Customer-Id", customer);
            return token.postProcessRequest(request);
        };
    }

    /** The BFF's service token acting for {@code customer} (X-Customer-Id, svc:on-behalf). */
    static RequestPostProcessor bffFor(String tenant, String customer) {
        RequestPostProcessor token = jwt().jwt(j -> j.claim("tenant_id", tenant)).authorities(
                new SimpleGrantedAuthority("SCOPE_svc:customer.write"), new SimpleGrantedAuthority("SCOPE_svc:on-behalf"));
        return request -> {
            request.addHeader("X-Customer-Id", customer);
            return token.postProcessRequest(request);
        };
    }

    static final String DBS_ACCOUNT = """
            {"name":"Rohan at DBS","accountId":"0123456789","bankCode":"DBSSSGSG"}""";

    @Test
    void satishAddsADbsAccountWithAStepUpBoundToTheAccountHeApproved() throws Exception {
        mvc.perform(post(P).with(bffFor("bank-a", "C-1001")).header("Idempotency-Key", "k-add-1").header("X-Step-Up-Token", "tok-1")
                        .contentType(MediaType.APPLICATION_JSON).content(DBS_ACCOUNT))
                .andExpect(status().isCreated()).andExpect(openApi().isValid("api/openapi.yaml"))
                .andExpect(jsonPath("$.name").value("Rohan at DBS"))
                .andExpect(jsonPath("$.newPayee").value(true))
                .andExpect(jsonPath("$.partyId").value("C-1001"));

        assertThat(iam.spends).hasSize(1);
        assertThat(iam.spends.get(0).action()).isEqualTo("PAYEE_ADD");
        assertThat(iam.spends.get(0).binding()).containsExactly(Map.entry("payeeType", "ACCOUNT"), Map.entry("payeeRef", "DBSSSGSG:0123456789"));
        assertThat(jdbc.sql("SELECT count(*) FROM cus_payee WHERE tenant_id='bank-a' AND party_id='C-1001'").query(Long.class).single()).isEqualTo(2);
        // Audit: who, what, which step-up; never the token.
        assertThat(jdbc.sql("SELECT action || '|' || party_id || '|' || auth_method FROM cus_payee_audit").query(String.class).single())
                .isEqualTo("ADDED|C-1001|PASSKEY");
        assertThat(jdbc.sql("SELECT count(*) FROM cus_payee_audit WHERE detail LIKE '%tok-1%' OR authorisation_ref LIKE '%tok-1%'")
                .query(Long.class).single()).isZero();
        // One domain event, keyed by the payee, with no account number, name or token in it.
        assertThat(jdbc.sql("SELECT event_type FROM cus_outbox").query(String.class).single()).isEqualTo("customer.payee.added.v1");
        assertThat(jdbc.sql("SELECT count(*) FROM cus_outbox WHERE payload::text LIKE '%0123456789%' OR payload::text LIKE '%Rohan%' OR payload::text LIKE '%tok-1%'")
                .query(Long.class).single()).isZero();
    }

    @Test
    void aReplayWithTheSameKeyAnswersTheFirstResultAndAddsNothing() throws Exception {
        String first = mvc.perform(post(P).with(bffFor("bank-a", "C-1001")).header("Idempotency-Key", "k-add-2").header("X-Step-Up-Token", "tok-2")
                        .contentType(MediaType.APPLICATION_JSON).content(DBS_ACCOUNT))
                .andExpect(status().isCreated()).andReturn().getResponse().getContentAsString();
        mvc.perform(post(P).with(bffFor("bank-a", "C-1001")).header("Idempotency-Key", "k-add-2").header("X-Step-Up-Token", "tok-2")
                        .contentType(MediaType.APPLICATION_JSON).content(DBS_ACCOUNT))
                .andExpect(status().isOk()).andExpect(header().string("Idempotency-Replayed", "true"))
                .andExpect(result -> assertThat(result.getResponse().getContentAsString()).isEqualTo(first));
        assertThat(jdbc.sql("SELECT count(*) FROM cus_payee WHERE party_id='C-1001'").query(Long.class).single()).isEqualTo(2);
        assertThat(iam.spends).hasSize(1);
    }

    @Test
    void addingWithoutAStepUpTokenChangesNothing() throws Exception {
        mvc.perform(post(P).with(bffFor("bank-a", "C-1001")).header("Idempotency-Key", "k-add-3")
                        .contentType(MediaType.APPLICATION_JSON).content(DBS_ACCOUNT))
                .andExpect(status().isUnprocessableEntity()).andExpect(openApi().isValid("api/openapi.yaml")).andExpect(jsonPath("$.code").value("STEP_UP_REQUIRED"));
        assertThat(iam.spends).isEmpty();
        assertThat(jdbc.sql("SELECT count(*) FROM cus_payee WHERE party_id='C-1001'").query(Long.class).single()).isEqualTo(1);
    }

    @Test
    void aStepUpIamRefusesChangesNothingAndTheAnswerIsGeneric() throws Exception {
        mvc.perform(post(P).with(bffFor("bank-a", "C-1001")).header("Idempotency-Key", "k-add-4").header("X-Step-Up-Token", "bad-token")
                        .contentType(MediaType.APPLICATION_JSON).content(DBS_ACCOUNT))
                .andExpect(status().isUnprocessableEntity()).andExpect(jsonPath("$.code").value("STEP_UP_INVALID"));
        assertThat(jdbc.sql("SELECT count(*) FROM cus_payee WHERE party_id='C-1001'").query(Long.class).single()).isEqualTo(1);
        assertThat(jdbc.sql("SELECT count(*) FROM cus_payee_audit").query(Long.class).single()).isZero();
    }

    @Test
    void whenIamIsDownNothingChangesAndTheSameKeyWorksOnceItIsBack() throws Exception {
        iam.down = true;
        mvc.perform(post(P).with(bffFor("bank-a", "C-1001")).header("Idempotency-Key", "k-add-5").header("X-Step-Up-Token", "tok-5")
                        .contentType(MediaType.APPLICATION_JSON).content(DBS_ACCOUNT))
                .andExpect(status().isServiceUnavailable()).andExpect(jsonPath("$.code").value("STEP_UP_UNAVAILABLE"));
        assertThat(jdbc.sql("SELECT count(*) FROM cus_payee WHERE party_id='C-1001'").query(Long.class).single()).isEqualTo(1);
        iam.down = false;
        mvc.perform(post(P).with(bffFor("bank-a", "C-1001")).header("Idempotency-Key", "k-add-5").header("X-Step-Up-Token", "tok-5")
                        .contentType(MediaType.APPLICATION_JSON).content(DBS_ACCOUNT))
                .andExpect(status().isCreated());
    }

    @Test
    void theSameDestinationTwiceIsAConflictAndAProxyPayeeNeedsItsTypeAndValue() throws Exception {
        String rohan = """
                {"name":"Rohan again","accountId":"100-300001-5","bankCode":"HORUSSGSG"}""";
        mvc.perform(post(P).with(bffFor("bank-a", "C-1001")).header("Idempotency-Key", "k-add-6").header("X-Step-Up-Token", "tok-6")
                        .contentType(MediaType.APPLICATION_JSON).content(rohan))
                .andExpect(status().isConflict()).andExpect(jsonPath("$.code").value("PAYEE_EXISTS"));
        mvc.perform(post(P).with(bffFor("bank-a", "C-1001")).header("Idempotency-Key", "k-add-7").header("X-Step-Up-Token", "tok-7")
                        .contentType(MediaType.APPLICATION_JSON).content("{\"name\":\"Tan\",\"proxyType\":\"PAYNOW_MOBILE\"}"))
                .andExpect(status().isUnprocessableEntity());
        mvc.perform(post(P).with(bffFor("bank-a", "C-1001")).header("Idempotency-Key", "k-add-8").header("X-Step-Up-Token", "tok-8")
                        .contentType(MediaType.APPLICATION_JSON).content("{\"name\":\"Tan\",\"proxyType\":\"PAYNOW_MOBILE\",\"proxyValue\":\"+6591112222\"}"))
                .andExpect(status().isCreated());
        assertThat(iam.spends.get(iam.spends.size() - 1).binding()).containsEntry("payeeType", "PROXY")
                .containsEntry("payeeRef", "PAYNOW_MOBILE:+6591112222");
    }

    @Test
    void aBodyThatNamesAnotherCustomerIsRefusedAndTheOnBehalfCustomerWins() throws Exception {
        mvc.perform(post("/api/v1/parties/C-1002/payees").with(bffFor("bank-a", "C-1001")).header("Idempotency-Key", "k-add-9")
                        .header("X-Step-Up-Token", "tok-9").contentType(MediaType.APPLICATION_JSON).content(DBS_ACCOUNT))
                .andExpect(status().isForbidden()).andExpect(jsonPath("$.code").value("CUSTOMER_MISMATCH"));
        assertThat(iam.spends).isEmpty();
    }

    @Test
    void satishRenamesAPayeeWithAStepUpBoundToTheIdAndTheNewName() throws Exception {
        mvc.perform(post(P + "/" + SEEDED + ":rename").with(bffFor("bank-a", "C-1001")).header("Idempotency-Key", "k-ren-1").header("X-Step-Up-Token", "tok-r1")
                        .contentType(MediaType.APPLICATION_JSON).content("{\"name\":\"  Rohan (rent)  \"}"))
                .andExpect(status().isOk()).andExpect(openApi().isValid("api/openapi.yaml")).andExpect(jsonPath("$.name").value("Rohan (rent)"));
        assertThat(iam.spends.get(0).action()).isEqualTo("PAYEE_RENAME");
        assertThat(iam.spends.get(0).binding()).containsExactly(Map.entry("payeeId", SEEDED), Map.entry("name", "Rohan (rent)"));
        assertThat(jdbc.sql("SELECT action FROM cus_payee_audit").query(String.class).single()).isEqualTo("RENAMED");
    }

    @Test
    void satishDeletesAPayeeAndItNoLongerAppears() throws Exception {
        mvc.perform(delete(P + "/" + SEEDED).with(bffFor("bank-a", "C-1001")).header("Idempotency-Key", "k-del-1").header("X-Step-Up-Token", "tok-d1"))
                .andExpect(status().isOk()).andExpect(openApi().isValid("api/openapi.yaml")).andExpect(jsonPath("$.payeeId").value(SEEDED));
        assertThat(iam.spends.get(0).action()).isEqualTo("PAYEE_DELETE");
        assertThat(jdbc.sql("SELECT count(*) FROM cus_payee WHERE payee_id = ?").param(SEEDED).query(Long.class).single()).isZero();
        assertThat(jdbc.sql("SELECT action FROM cus_payee_audit").query(String.class).single()).isEqualTo("DELETED");
        // The replay answers the first result; it does not 404 and does not spend again.
        mvc.perform(delete(P + "/" + SEEDED).with(bffFor("bank-a", "C-1001")).header("Idempotency-Key", "k-del-1").header("X-Step-Up-Token", "tok-d1"))
                .andExpect(status().isOk()).andExpect(header().string("Idempotency-Replayed", "true"));
        assertThat(iam.spends).hasSize(1);
    }

    @Test
    void anotherCustomersPayeeAndAnUnknownIdAnswerTheSame404() throws Exception {
        String foreign = "pye_01JD0000000000000000000009";
        String unknown = "pye_01JD00000000000000000NOPE1";
        String a = mvc.perform(delete(P + "/" + foreign).with(bffFor("bank-a", "C-1001")).header("Idempotency-Key", "k-del-2").header("X-Step-Up-Token", "tok-d2"))
                .andExpect(status().isNotFound()).andExpect(openApi().isValid("api/openapi.yaml")).andExpect(jsonPath("$.code").value("PAYEE_NOT_FOUND")).andReturn().getResponse().getContentAsString();
        String b = mvc.perform(delete(P + "/" + unknown).with(bffFor("bank-a", "C-1001")).header("Idempotency-Key", "k-del-3").header("X-Step-Up-Token", "tok-d3"))
                .andExpect(status().isNotFound()).andExpect(openApi().isValid("api/openapi.yaml")).andExpect(jsonPath("$.code").value("PAYEE_NOT_FOUND")).andReturn().getResponse().getContentAsString();
        assertThat(a.replaceAll("\"(correlationId|instance)\":\"[^\"]*\"", "")).isEqualTo(b.replaceAll("\"(correlationId|instance)\":\"[^\"]*\"", ""));
        mvc.perform(post(P + "/" + foreign + ":rename").with(bffFor("bank-a", "C-1001")).header("Idempotency-Key", "k-ren-2").header("X-Step-Up-Token", "tok-r2")
                        .contentType(MediaType.APPLICATION_JSON).content("{\"name\":\"Mine now\"}"))
                .andExpect(status().isNotFound());
        assertThat(jdbc.sql("SELECT name FROM cus_payee WHERE payee_id = ?").param(foreign).query(String.class).single()).isEqualTo("Mei Lin Savings");
    }

    @Test
    void aPayeeOfAnotherTenantIsNotFoundEvenForTheSamePartyId() throws Exception {
        mvc.perform(delete(P + "/" + SEEDED).with(bffFor("bank-b", "C-1001")).header("Idempotency-Key", "k-del-4").header("X-Step-Up-Token", "tok-d4"))
                .andExpect(status().isNotFound());
        assertThat(jdbc.sql("SELECT count(*) FROM cus_payee WHERE payee_id = ?").param(SEEDED).query(Long.class).single()).isEqualTo(1);
    }

    @Test
    void theBffCannotRecordAFirstPayment() throws Exception {
        mvc.perform(post(P + "/" + SEEDED + "/first-payment").with(bffFor("bank-a", "C-1001")).header("Idempotency-Key", "k-fp-bff"))
                .andExpect(status().isForbidden());
    }

    @Test
    void theFirstSignedPaymentClearsTheNewFlagOnceAndIsAudited() throws Exception {
        var token = jwt().jwt(j -> j.claim("tenant_id", "bank-a")).authorities(
                new SimpleGrantedAuthority("SCOPE_svc:customer.read"), new SimpleGrantedAuthority("SCOPE_svc:on-behalf"));
        RequestPostProcessor reader = request -> {
            request.addHeader("X-Customer-Id", "C-1001");
            return token.postProcessRequest(request);
        };
        mvc.perform(get("/api/v1/payees/" + SEEDED + "/facts").with(reader)).andExpect(jsonPath("$.newPayee").value(true));
        mvc.perform(post(P + "/" + SEEDED + "/first-payment").with(paymentsFor("bank-a", "C-1001")).header("Idempotency-Key", "k-fp-1"))
                .andExpect(status().isOk()).andExpect(jsonPath("$.newPayee").value(false));
        mvc.perform(post(P + "/" + SEEDED + "/first-payment").with(paymentsFor("bank-a", "C-1001")).header("Idempotency-Key", "k-fp-2"))
                .andExpect(status().isOk()).andExpect(jsonPath("$.newPayee").value(false));
        assertThat(jdbc.sql("SELECT count(*) FROM cus_payee_audit WHERE action = 'FIRST_PAYMENT_RECORDED'").query(Long.class).single()).isEqualTo(1);
        mvc.perform(get("/api/v1/payees/" + SEEDED + "/facts").with(reader)).andExpect(jsonPath("$.newPayee").value(false));
        assertThat(iam.spends).isEmpty(); // payments spent the step-up for the payment; nothing is spent here
    }

    @Test
    void theAuditTrailCannotBeChanged() throws Exception {
        mvc.perform(delete(P + "/" + SEEDED).with(bffFor("bank-a", "C-1001")).header("Idempotency-Key", "k-del-5").header("X-Step-Up-Token", "tok-d5"))
                .andExpect(status().isOk());
        assertThatThrownBy(() -> jdbc.sql("UPDATE cus_payee_audit SET action = 'ADDED'").update()).hasMessageContaining("append-only");
        assertThatThrownBy(() -> jdbc.sql("DELETE FROM cus_payee_audit").update()).hasMessageContaining("append-only");
    }

    @Test
    void aTokenWithoutTheWriteScopeCannotChangePayees() throws Exception {
        var readOnly = jwt().jwt(j -> j.claim("tenant_id", "bank-a")).authorities(new SimpleGrantedAuthority("SCOPE_svc:customer.read"),
                new SimpleGrantedAuthority("SCOPE_svc:on-behalf"));
        mvc.perform(delete(P + "/" + SEEDED).with(readOnly).header("X-Customer-Id", "C-1001").header("Idempotency-Key", "k-del-6").header("X-Step-Up-Token", "tok-d6"))
                .andExpect(status().isForbidden());
    }
}
