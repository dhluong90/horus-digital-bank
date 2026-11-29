package com.horus.bap.ledger;

import static com.atlassian.oai.validator.mockmvc.OpenApiValidationMatchers.openApi;
import static org.assertj.core.api.Assertions.assertThat;
import static org.springframework.security.test.web.servlet.request.SecurityMockMvcRequestPostProcessors.jwt;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.header;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import javax.sql.DataSource;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.webmvc.test.autoconfigure.AutoConfigureMockMvc;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.test.context.TestConfiguration;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Primary;
import org.springframework.core.io.ClassPathResource;
import org.springframework.http.MediaType;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.jdbc.datasource.init.ResourceDatabasePopulator;
import org.springframework.security.oauth2.jwt.JwtDecoder;
import org.springframework.test.context.DynamicPropertyRegistry;
import org.springframework.test.context.DynamicPropertySource;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.request.RequestPostProcessor;
import org.testcontainers.postgresql.PostgreSQLContainer;

/** The ledger API against a real PostgreSQL, a fake core, and the OpenAPI contract (Swagger Request Validator). */
@SpringBootTest(properties = {"horus.events.relay-enabled=false", "spring.kafka.admin.fail-fast=false"})
@AutoConfigureMockMvc
class LedgerApiTest {

    static final PostgreSQLContainer POSTGRES = new PostgreSQLContainer("postgres:17-alpine");

    static {
        POSTGRES.start();
    }

    @DynamicPropertySource
    static void props(DynamicPropertyRegistry r) {
        r.add("spring.datasource.url", () -> POSTGRES.getJdbcUrl() + "&currentSchema=ledger");
        r.add("spring.datasource.username", POSTGRES::getUsername);
        r.add("spring.datasource.password", POSTGRES::getPassword);
        r.add("spring.flyway.locations", () -> "classpath:db/migration,classpath:db/seed");
    }

    @TestConfiguration
    static class Fakes {
        @Bean
        @Primary
        FakeCore fakeCore() {
            return new FakeCore();
        }

        @Bean
        JwtDecoder jwtDecoder() {
            return token -> {
                throw new IllegalStateException("tests use the jwt() post processor");
            };
        }
    }

    static final String SATISH_EVERYDAY = "acc_01JD00000000000000000000A1";
    static final String SATISH_SAVINGS = "acc_01JD00000000000000000000A2";
    static final String ROHAN_EVERYDAY = "acc_01JD00000000000000000000R1";
    static final String SPEC = "api/openapi.yaml";

    @Autowired MockMvc mvc;
    @Autowired FakeCore core;
    @Autowired JdbcClient jdbc;
    @Autowired DataSource dataSource;

    @BeforeEach
    void reset() {
        core.reset();
        jdbc.sql("TRUNCATE led_journal_line, led_journal, led_hold_audit, led_hold, led_idempotency, led_outbox, led_tenant_policy").update();
        jdbc.sql("DELETE FROM led_account WHERE tenant_id <> 'bank-a'").update();
        jdbc.sql("DELETE FROM led_posting_scheme WHERE tenant_id <> 'bank-a' OR scheme NOT IN ('ONUS_TRANSFER','ONUS_BILL','FAST_OUT','INBOUND_CREDIT','UNAPPLIED','RETURN_CLEARING','FEE','GST')").update();
    }

    static RequestPostProcessor service() {
        return jwt().jwt(j -> j.claim("tenant_id", "bank-a")).authorities(
                new org.springframework.security.core.authority.SimpleGrantedAuthority("SCOPE_svc:ledger.write"),
                new org.springframework.security.core.authority.SimpleGrantedAuthority("SCOPE_svc:ledger.read"));
    }

    static RequestPostProcessor satish() {
        return jwt().jwt(j -> j.claim("tenant_id", "bank-a").claim("customer_id", "C-1001")).authorities(
                new org.springframework.security.core.authority.SimpleGrantedAuthority("SCOPE_svc:ledger.read"));
    }

    private String hold(String key, String account, long minor) throws Exception {
        var body = """
                {"paymentId":"pmt_01JD00000000000000000000P1","accountId":"%s","amount":{"currency":"SGD","amountMinor":%d}}"""
                .formatted(account, minor);
        var res = mvc.perform(post("/api/v1/holds").with(service()).header("Idempotency-Key", key)
                        .contentType(MediaType.APPLICATION_JSON).content(body))
                .andExpect(status().isCreated()).andExpect(openApi().isValid(SPEC)).andReturn();
        return com.jayway.jsonpath.JsonPath.read(res.getResponse().getContentAsString(), "$.holdId");
    }

    @Test
    void satishSeesBothAccountsWithBalancesFromTheCore() throws Exception {
        mvc.perform(get("/api/v1/accounts").with(satish()))
                .andExpect(status().isOk()).andExpect(openApi().isValid(SPEC))
                .andExpect(jsonPath("$.data.length()").value(2))
                .andExpect(jsonPath("$.data[0].name").value("Everyday"))
                .andExpect(jsonPath("$.data[0].balance.amountMinor").value(500000))
                .andExpect(jsonPath("$.data[1].balance.amountMinor").value(1000000));
    }

    @Test
    void aServiceTokenWithOnBehalfActsForTheCustomerNamedInTheHeader() throws Exception {
        var bff = jwt().jwt(j -> j.claim("tenant_id", "bank-a")).authorities(
                new org.springframework.security.core.authority.SimpleGrantedAuthority("SCOPE_svc:ledger.read"),
                new org.springframework.security.core.authority.SimpleGrantedAuthority("SCOPE_svc:on-behalf"));
        mvc.perform(get("/api/v1/accounts").with(bff).header("X-Tenant-Id", "bank-a").header("X-Customer-Id", "C-1001"))
                .andExpect(status().isOk()).andExpect(jsonPath("$.data.length()").value(2));
    }

    @Test
    void theCustomerHeaderIsIgnoredWithoutOnBehalfSoNobodyCanNameAnotherCustomer() throws Exception {
        mvc.perform(get("/api/v1/accounts").with(service()).header("X-Tenant-Id", "bank-a").header("X-Customer-Id", "C-1001"))
                .andExpect(status().isForbidden()).andExpect(jsonPath("$.code").value("CUSTOMER_MISSING"));
    }

    @Test
    void anotherPartysAccountIsNotFound() throws Exception {
        mvc.perform(get("/api/v1/accounts/" + ROHAN_EVERYDAY + "/balance").with(satish()))
                .andExpect(status().isNotFound()).andExpect(openApi().isValid(SPEC))
                .andExpect(jsonPath("$.code").value("ACCOUNT_NOT_FOUND"));
    }

    @Test
    void holdReducesAvailableBalanceAndReplayReturnsTheSameHold() throws Exception {
        String holdId = hold("k-1", SATISH_EVERYDAY, 20000);
        mvc.perform(get("/api/v1/accounts/" + SATISH_EVERYDAY + "/balance").with(satish()))
                .andExpect(jsonPath("$.balance.amountMinor").value(500000))
                .andExpect(jsonPath("$.availableBalance.amountMinor").value(480000));
        var replay = mvc.perform(post("/api/v1/holds").with(service()).header("Idempotency-Key", "k-1")
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"paymentId\":\"pmt_01JD00000000000000000000P1\",\"accountId\":\"" + SATISH_EVERYDAY
                                + "\",\"amount\":{\"currency\":\"SGD\",\"amountMinor\":20000}}"))
                .andExpect(status().isOk()).andExpect(header().string("Idempotency-Replayed", "true"))
                .andExpect(jsonPath("$.holdId").value(holdId)).andExpect(openApi().isValid(SPEC));
        assertThat(jdbc.sql("SELECT count(*) FROM led_hold").query(Integer.class).single()).isEqualTo(1);
    }

    @Test
    void sameKeyWithADifferentAmountIsRefused() throws Exception {
        hold("k-2", SATISH_EVERYDAY, 20000);
        mvc.perform(post("/api/v1/holds").with(service()).header("Idempotency-Key", "k-2").contentType(MediaType.APPLICATION_JSON)
                        .content("{\"paymentId\":\"pmt_01JD00000000000000000000P1\",\"accountId\":\"" + SATISH_EVERYDAY
                                + "\",\"amount\":{\"currency\":\"SGD\",\"amountMinor\":30000}}"))
                .andExpect(status().isUnprocessableEntity()).andExpect(openApi().isValid(SPEC))
                .andExpect(jsonPath("$.code").value("IDEMPOTENCY_KEY_REUSE_MISMATCH"));
    }

    @Test
    void holdAboveTheAvailableBalanceIsRefusedAndNothingIsStored() throws Exception {
        mvc.perform(post("/api/v1/holds").with(service()).header("Idempotency-Key", "k-3").contentType(MediaType.APPLICATION_JSON)
                        .content("{\"paymentId\":\"pmt_01JD00000000000000000000P1\",\"accountId\":\"" + SATISH_EVERYDAY
                                + "\",\"amount\":{\"currency\":\"SGD\",\"amountMinor\":500001}}"))
                .andExpect(status().isUnprocessableEntity()).andExpect(openApi().isValid(SPEC))
                .andExpect(jsonPath("$.code").value("INSUFFICIENT_FUNDS"));
        assertThat(jdbc.sql("SELECT count(*) FROM led_hold").query(Integer.class).single()).isZero();
    }

    @Test
    void captureMovesMoneyOnceAndPostsABalancedJournal() throws Exception {
        String holdId = hold("k-4", SATISH_EVERYDAY, 20000);
        var body = "{\"creditAccountId\":\"" + ROHAN_EVERYDAY + "\"}";
        var first = mvc.perform(post("/api/v1/holds/" + holdId + ":capture").with(service()).header("Idempotency-Key", "k-5")
                        .contentType(MediaType.APPLICATION_JSON).content(body))
                .andExpect(status().isOk()).andExpect(openApi().isValid(SPEC))
                .andExpect(jsonPath("$.status").value("POSTED")).andExpect(jsonPath("$.coreSyncStatus").value("SYNCED"))
                .andExpect(jsonPath("$.lines.length()").value(2)).andReturn();
        String journalId = com.jayway.jsonpath.JsonPath.read(first.getResponse().getContentAsString(), "$.journalId");
        mvc.perform(post("/api/v1/holds/" + holdId + ":capture").with(service()).header("Idempotency-Key", "k-5")
                        .contentType(MediaType.APPLICATION_JSON).content(body))
                .andExpect(status().isOk()).andExpect(jsonPath("$.journalId").value(journalId));
        assertThat(core.balanceOf("100-200001-1")).isEqualTo(480000);
        assertThat(core.balanceOf("100-300001-5")).isEqualTo(50000);
        assertThat(core.postingCalls).isEqualTo(1);
        mvc.perform(get("/api/v1/journals/" + journalId).with(service())).andExpect(status().isOk()).andExpect(openApi().isValid(SPEC));
        assertThat(jdbc.sql("SELECT count(*) FROM led_outbox WHERE event_type = 'ledger.journal.posted.v1'").query(Integer.class).single())
                .isEqualTo(1);
    }

    @Test
    void releaseFreesTheAmountAndACapturedHoldCannotBeReleased() throws Exception {
        String holdId = hold("k-6", SATISH_EVERYDAY, 20000);
        mvc.perform(post("/api/v1/holds/" + holdId + ":release").with(service()).header("Idempotency-Key", "k-7"))
                .andExpect(status().isOk()).andExpect(openApi().isValid(SPEC)).andExpect(jsonPath("$.status").value("RELEASED"));
        mvc.perform(get("/api/v1/accounts/" + SATISH_EVERYDAY + "/balance").with(satish()))
                .andExpect(jsonPath("$.availableBalance.amountMinor").value(500000));
        mvc.perform(post("/api/v1/holds/" + holdId + ":capture").with(service()).header("Idempotency-Key", "k-8")
                        .contentType(MediaType.APPLICATION_JSON).content("{\"creditAccountId\":\"" + ROHAN_EVERYDAY + "\"}"))
                .andExpect(status().isConflict()).andExpect(openApi().isValid(SPEC))
                .andExpect(jsonPath("$.code").value("HOLD_STATE_CONFLICT"));
    }

    @Test
    void coreDownPlacesNothingAndTheSameKeyCanBeRetried() throws Exception {
        core.down = true;
        var body = "{\"paymentId\":\"pmt_01JD00000000000000000000P1\",\"accountId\":\"" + SATISH_EVERYDAY
                + "\",\"amount\":{\"currency\":\"SGD\",\"amountMinor\":20000}}";
        mvc.perform(post("/api/v1/holds").with(service()).header("Idempotency-Key", "k-9").contentType(MediaType.APPLICATION_JSON).content(body))
                .andExpect(status().isServiceUnavailable()).andExpect(openApi().isValid(SPEC))
                .andExpect(jsonPath("$.code").value("CORE_UNAVAILABLE"));
        assertThat(jdbc.sql("SELECT count(*) FROM led_hold").query(Integer.class).single()).isZero();
        core.down = false;
        mvc.perform(post("/api/v1/holds").with(service()).header("Idempotency-Key", "k-9").contentType(MediaType.APPLICATION_JSON).content(body))
                .andExpect(status().isCreated());
    }

    @Test
    void aCustomerTokenCannotPlaceHolds() throws Exception {
        mvc.perform(post("/api/v1/holds").with(satish()).header("Idempotency-Key", "k-10").contentType(MediaType.APPLICATION_JSON)
                        .content("{}")).andExpect(status().isForbidden());
    }

    @Test
    void noTokenIsUnauthorised() throws Exception {
        mvc.perform(get("/api/v1/accounts")).andExpect(status().isUnauthorized());
    }

    @Test
    void accountFactsReturnsStatusProductAndRestrictionsForSeededAccountAnd404WhenUnknown() throws Exception {
        mvc.perform(get("/api/v1/accounts/" + SATISH_EVERYDAY + "/facts").with(service()))
                .andExpect(status().isOk()).andExpect(openApi().isValid(SPEC))
                .andExpect(jsonPath("$.accountId").value(SATISH_EVERYDAY))
                .andExpect(jsonPath("$.status").value("ACTIVE"))
                .andExpect(jsonPath("$.productCode").value("EVERYDAY"))
                .andExpect(jsonPath("$.restrictions.length()").value(0));

        mvc.perform(get("/api/v1/accounts/acc_01JD00000000000000009999ZZ/facts").with(service()))
                .andExpect(status().isNotFound()).andExpect(openApi().isValid(SPEC))
                .andExpect(jsonPath("$.code").value("ACCOUNT_NOT_FOUND"));
    }

    @Test
    void holdExpiryExtendSweepAndIdempotentReleaseByKeyWorkEndToEnd() throws Exception {
        String extBody = "{\"paymentId\":\"pmt_01JD00000000000000000000E1\",\"accountId\":\"" + SATISH_EVERYDAY
                + "\",\"amount\":{\"currency\":\"SGD\",\"amountMinor\":25000},\"expiresAt\":\"2099-01-01T00:00:00Z\"}";
        var placed = mvc.perform(post("/api/v1/holds").with(service()).header("Idempotency-Key", "hold-ext-1")
                        .contentType(MediaType.APPLICATION_JSON).content(extBody))
                .andExpect(status().isCreated()).andExpect(openApi().isValid(SPEC))
                .andExpect(jsonPath("$.expiresAt").value("2099-01-01T00:00:00Z")).andReturn();
        String holdId = com.jayway.jsonpath.JsonPath.read(placed.getResponse().getContentAsString(), "$.holdId");

        // Extend active hold
        mvc.perform(post("/api/v1/holds/" + holdId + ":extend").with(service()).header("Idempotency-Key", "ext-1")
                        .contentType(MediaType.APPLICATION_JSON).content("{\"expiresAt\":\"2099-02-01T00:00:00Z\"}"))
                .andExpect(status().isOk()).andExpect(openApi().isValid(SPEC))
                .andExpect(jsonPath("$.expiresAt").value("2099-02-01T00:00:00Z"));

        // Release by key safely frees the balance and repeating with a new Idempotency-Key is a no-op
        mvc.perform(post("/api/v1/holds:release-by-key").with(service()).header("Idempotency-Key", "relkey-1")
                        .contentType(MediaType.APPLICATION_JSON).content("{\"holdKey\":\"hold-ext-1\"}"))
                .andExpect(status().isOk()).andExpect(openApi().isValid(SPEC))
                .andExpect(jsonPath("$.status").value("RELEASED"))
                .andExpect(jsonPath("$.holdId").value(holdId));
        mvc.perform(get("/api/v1/accounts/" + SATISH_EVERYDAY + "/balance").with(satish()))
                .andExpect(jsonPath("$.availableBalance.amountMinor").value(500000));
        mvc.perform(post("/api/v1/holds:release-by-key").with(service()).header("Idempotency-Key", "relkey-2")
                        .contentType(MediaType.APPLICATION_JSON).content("{\"holdKey\":\"hold-ext-1\"}"))
                .andExpect(status().isOk()).andExpect(openApi().isValid(SPEC))
                .andExpect(jsonPath("$.status").value("RELEASED"));
        mvc.perform(post("/api/v1/holds:release-by-key").with(service()).header("Idempotency-Key", "relkey-3")
                        .contentType(MediaType.APPLICATION_JSON).content("{\"holdKey\":\"never-placed\"}"))
                .andExpect(status().isOk()).andExpect(openApi().isValid(SPEC))
                .andExpect(jsonPath("$.status").value("NOOP"));

        // Place another hold, expire it, and sweep it
        String expBody = "{\"paymentId\":\"pmt_01JD00000000000000000000E2\",\"accountId\":\"" + SATISH_EVERYDAY
                + "\",\"amount\":{\"currency\":\"SGD\",\"amountMinor\":30000}}";
        var expPlaced = mvc.perform(post("/api/v1/holds").with(service()).header("Idempotency-Key", "hold-sweep-1")
                        .contentType(MediaType.APPLICATION_JSON).content(expBody))
                .andExpect(status().isCreated()).andReturn();
        String expHoldId = com.jayway.jsonpath.JsonPath.read(expPlaced.getResponse().getContentAsString(), "$.holdId");
        jdbc.sql("UPDATE led_hold SET expires_at = now() - interval '5 minutes' WHERE hold_id = ?").params(expHoldId).update();

        mvc.perform(post("/api/v1/holds:sweep-expired").with(service()).header("Idempotency-Key", "sweep-1"))
                .andExpect(status().isOk()).andExpect(openApi().isValid(SPEC))
                .andExpect(jsonPath("$.sweptCount").value(1))
                .andExpect(jsonPath("$.holdIds[0]").value(expHoldId));
        mvc.perform(get("/api/v1/accounts/" + SATISH_EVERYDAY + "/balance").with(satish()))
                .andExpect(jsonPath("$.availableBalance.amountMinor").value(500000));
        assertThat(jdbc.sql("SELECT status FROM led_hold WHERE hold_id = ?").params(expHoldId).query(String.class).single())
                .isEqualTo("EXPIRED");
        assertThat(jdbc.sql("SELECT count(*) FROM led_outbox WHERE event_type = 'ledger.hold.expired.v1'").query(Integer.class).single())
                .isEqualTo(1);
    }

    @Test
    void closeOfBusinessPolicyRejectsHoldsPerTenantAndDifferentiatesTenants() throws Exception {
        String bankBAccount = "acc_01JD00000000000000000000B1";
        jdbc.sql("""
                INSERT INTO led_account (tenant_id, account_id, party_id, core_account_id, name, masked_number, currency)
                VALUES ('bank-b', ?, 'C-2001', '100-400001-1', 'Everyday', '****4001', 'SGD')
                """).params(bankBAccount).update();
        var bankBService = jwt().jwt(j -> j.claim("tenant_id", "bank-b")).authorities(
                new org.springframework.security.core.authority.SimpleGrantedAuthority("SCOPE_svc:ledger.write"),
                new org.springframework.security.core.authority.SimpleGrantedAuthority("SCOPE_svc:ledger.read"));

        mvc.perform(get("/api/v1/cob-policies").with(service()))
                .andExpect(status().isOk()).andExpect(openApi().isValid(SPEC))
                .andExpect(jsonPath("$.timeZone").value("Asia/Singapore"))
                .andExpect(jsonPath("$.cobOpen").value(false))
                .andExpect(jsonPath("$.closedNow").value(false));

        String closeReq = "{\"timeZone\":\"Asia/Singapore\",\"cobOpen\":true,\"cobStart\":\"23:30:00\",\"cobEnd\":\"00:30:00\",\"cobPolicy\":\"REJECT\"}";
        mvc.perform(post("/api/v1/cob-policies").with(service()).header("Idempotency-Key", "cob-close-1")
                        .contentType(MediaType.APPLICATION_JSON).content(closeReq))
                .andExpect(status().isOk()).andExpect(openApi().isValid(SPEC))
                .andExpect(jsonPath("$.cobOpen").value(true))
                .andExpect(jsonPath("$.closedNow").value(true))
                .andExpect(jsonPath("$.cobPolicy").value("REJECT"));

        String bankAHold = "{\"paymentId\":\"pmt_01JD00000000000000000000C1\",\"accountId\":\"" + SATISH_EVERYDAY
                + "\",\"amount\":{\"currency\":\"SGD\",\"amountMinor\":10000}}";
        mvc.perform(post("/api/v1/holds").with(service()).header("Idempotency-Key", "cob-hold-a1")
                        .contentType(MediaType.APPLICATION_JSON).content(bankAHold))
                .andExpect(status().isUnprocessableEntity()).andExpect(openApi().isValid(SPEC))
                .andExpect(jsonPath("$.code").value("CORE_CLOSED"));

        // bank-b remains unaffected and can still place holds
        String bankBHold = "{\"paymentId\":\"pmt_01JD00000000000000000000C2\",\"accountId\":\"" + bankBAccount
                + "\",\"amount\":{\"currency\":\"SGD\",\"amountMinor\":10000}}";
        mvc.perform(post("/api/v1/holds").with(bankBService).header("Idempotency-Key", "cob-hold-b1")
                        .contentType(MediaType.APPLICATION_JSON).content(bankBHold))
                .andExpect(status().isCreated()).andExpect(openApi().isValid(SPEC));

        // Switching bank-a policy to STAND_IN allows holds even while cobOpen is true
        String standInReq = "{\"timeZone\":\"Asia/Singapore\",\"cobOpen\":true,\"cobPolicy\":\"STAND_IN\"}";
        mvc.perform(post("/api/v1/cob-policies").with(service()).header("Idempotency-Key", "cob-standin-1")
                        .contentType(MediaType.APPLICATION_JSON).content(standInReq))
                .andExpect(status().isOk()).andExpect(openApi().isValid(SPEC))
                .andExpect(jsonPath("$.cobPolicy").value("STAND_IN"));

        mvc.perform(post("/api/v1/holds").with(service()).header("Idempotency-Key", "cob-hold-a2")
                        .contentType(MediaType.APPLICATION_JSON).content(bankAHold))
                .andExpect(status().isCreated()).andExpect(openApi().isValid(SPEC));
    }

    @Test
    void postingSchemesMapGlAccountsAndRefuseUnmappedRail() throws Exception {
        mvc.perform(get("/api/v1/posting-schemes").with(service()))
                .andExpect(status().isOk()).andExpect(openApi().isValid(SPEC))
                .andExpect(jsonPath("$.data.length()").value(8));

        // 1. On-us transfer maps both lines to L-2020
        String onusHold = hold("gl-hold-1", SATISH_EVERYDAY, 15000);
        mvc.perform(post("/api/v1/holds/" + onusHold + ":capture").with(service()).header("Idempotency-Key", "gl-cap-1")
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"creditAccountId\":\"" + SATISH_SAVINGS + "\"}"))
                .andExpect(status().isOk()).andExpect(openApi().isValid(SPEC))
                .andExpect(jsonPath("$.postingScheme").value("ONUS_TRANSFER"))
                .andExpect(jsonPath("$.lines[0].glCode").value("L-2020"))
                .andExpect(jsonPath("$.lines[1].glCode").value("L-2020"));

        // 2. FAST_OUT captures hold to GL-L-2320 without requiring a customer credit account
        String fastHold = hold("gl-hold-2", SATISH_EVERYDAY, 25000);
        mvc.perform(post("/api/v1/holds/" + fastHold + ":capture").with(service()).header("Idempotency-Key", "gl-cap-2")
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"scheme\":\"FAST_OUT\"}"))
                .andExpect(status().isOk()).andExpect(openApi().isValid(SPEC))
                .andExpect(jsonPath("$.postingScheme").value("FAST_OUT"))
                .andExpect(jsonPath("$.lines[0].accountId").value(SATISH_EVERYDAY))
                .andExpect(jsonPath("$.lines[0].glCode").value("L-2020"))
                .andExpect(jsonPath("$.lines[1].accountId").value("GL-L-2320"))
                .andExpect(jsonPath("$.lines[1].glCode").value("L-2320"));
        assertThat(core.balanceOf("GL-L-2320")).isEqualTo(25000L);

        // 3. Direct POST /api/v1/postings with ONUS_BILL credits L-2350
        mvc.perform(post("/api/v1/postings").with(service()).header("Idempotency-Key", "gl-post-bill")
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("""
                                {"paymentId":"pmt_01JD00000000000000000000B9","postingScheme":"ONUS_BILL","debitAccountId":"%s","amount":{"currency":"SGD","amountMinor":5000}}"""
                                .formatted(SATISH_EVERYDAY)))
                .andExpect(status().isCreated()).andExpect(openApi().isValid(SPEC))
                .andExpect(jsonPath("$.postingScheme").value("ONUS_BILL"))
                .andExpect(jsonPath("$.lines[1].accountId").value("GL-L-2350"))
                .andExpect(jsonPath("$.lines[1].glCode").value("L-2350"));
        assertThat(core.balanceOf("GL-L-2350")).isEqualTo(5000L);

        // 4. Unmapped rail/scheme is refused with 422 POSTING_SCHEME_UNMAPPED
        mvc.perform(post("/api/v1/postings").with(service()).header("Idempotency-Key", "gl-post-bad")
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("""
                                {"paymentId":"pmt_01JD00000000000000000000U1","postingScheme":"UNMAPPED_RAIL","debitAccountId":"%s","creditAccountId":"%s","amount":{"currency":"SGD","amountMinor":1000}}"""
                                .formatted(SATISH_EVERYDAY, SATISH_SAVINGS)))
                .andExpect(status().isUnprocessableEntity()).andExpect(openApi().isValid(SPEC))
                .andExpect(jsonPath("$.code").value("POSTING_SCHEME_UNMAPPED"));

        // 5. Registering a custom scheme makes it immediately runnable
        mvc.perform(post("/api/v1/posting-schemes").with(service()).header("Idempotency-Key", "gl-cfg-1")
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("""
                                {"scheme":"CUSTOM_FEE","debitGlCode":"L-2020","creditGlCode":"R-4020","creditCoreAccountId":"GL-R-4020"}"""))
                .andExpect(status().isOk()).andExpect(openApi().isValid(SPEC))
                .andExpect(jsonPath("$.scheme").value("CUSTOM_FEE"));

        mvc.perform(post("/api/v1/postings").with(service()).header("Idempotency-Key", "gl-post-custom")
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("""
                                {"paymentId":"pmt_01JD00000000000000000000C9","postingScheme":"CUSTOM_FEE","debitAccountId":"%s","amount":{"currency":"SGD","amountMinor":100}}"""
                                .formatted(SATISH_EVERYDAY)))
                .andExpect(status().isCreated()).andExpect(openApi().isValid(SPEC))
                .andExpect(jsonPath("$.lines[1].glCode").value("R-4020"));
    }

    @Test
    void demoSeedAccountsAndLimitsAreIdempotentForAllBankAParties() throws Exception {
        var populator = new ResourceDatabasePopulator(new ClassPathResource("db/seed/R__demo_seed.sql"));
        populator.execute(dataSource);
        populator.execute(dataSource);

        assertThat(jdbc.sql("SELECT count(*) FROM led_account WHERE tenant_id = 'bank-a'").query(Integer.class).single())
                .isEqualTo(6);
        assertThat(jdbc.sql("SELECT count(*) FROM led_account_limit WHERE tenant_id = 'bank-a'").query(Integer.class).single())
                .isEqualTo(6);

        mvc.perform(get("/api/v1/accounts/" + SATISH_EVERYDAY + "/facts").with(service()))
                .andExpect(status().isOk()).andExpect(openApi().isValid(SPEC))
                .andExpect(jsonPath("$.dailyLimit.amountMinor").value(500000))
                .andExpect(jsonPath("$.perTxLimit.amountMinor").value(300000));

        mvc.perform(get("/api/v1/accounts/acc_01JD00000000000000000000M1/facts").with(service()))
                .andExpect(status().isOk()).andExpect(openApi().isValid(SPEC))
                .andExpect(jsonPath("$.partyId").value("C-1003"))
                .andExpect(jsonPath("$.status").value("ACTIVE"))
                .andExpect(jsonPath("$.dailyLimit.amountMinor").value(100000))
                .andExpect(jsonPath("$.perTxLimit.amountMinor").value(50000));

        mvc.perform(get("/api/v1/accounts/acc_01JD00000000000000000000X1/facts").with(service()))
                .andExpect(status().isOk()).andExpect(openApi().isValid(SPEC))
                .andExpect(jsonPath("$.partyId").value("C-1004"))
                .andExpect(jsonPath("$.status").value("FROZEN"))
                .andExpect(jsonPath("$.restrictions[0]").value("LEGAL_HOLD"));

        var rohan = jwt().jwt(j -> j.claim("tenant_id", "bank-a").claim("customer_id", "C-1002")).authorities(
                new org.springframework.security.core.authority.SimpleGrantedAuthority("SCOPE_svc:ledger.read"));
        mvc.perform(get("/api/v1/accounts").with(rohan))
                .andExpect(status().isOk()).andExpect(openApi().isValid(SPEC))
                .andExpect(jsonPath("$.data.length()").value(2))
                .andExpect(jsonPath("$.data[0].balance.amountMinor").value(30000));
    }

    @Test
    void freezeHoldBlocksFundsRefusesStandardReleaseAndLiftsOnlyViaReviewedReleaseWithAudit() throws Exception {
        var maker = jwt().jwt(j -> j.claim("tenant_id", "bank-a").subject("analyst-1")).authorities(
                new org.springframework.security.core.authority.SimpleGrantedAuthority("SCOPE_svc:ledger.write"),
                new org.springframework.security.core.authority.SimpleGrantedAuthority("SCOPE_svc:ledger.read"));
        var checker = jwt().jwt(j -> j.claim("tenant_id", "bank-a").subject("checker-1")).authorities(
                new org.springframework.security.core.authority.SimpleGrantedAuthority("SCOPE_svc:ledger.write"),
                new org.springframework.security.core.authority.SimpleGrantedAuthority("SCOPE_svc:ledger.read"));

        String freezeReq = """
                {"paymentId":"pmt_01JD00000000000000000000F1","accountId":"%s","amount":{"currency":"SGD","amountMinor":25000},"holdType":"FREEZE","reason":"Sanctions hit REF-100"}"""
                .formatted(SATISH_EVERYDAY);
        var placed = mvc.perform(post("/api/v1/holds").with(maker).header("Idempotency-Key", "freeze-k-1")
                        .contentType(MediaType.APPLICATION_JSON).content(freezeReq))
                .andExpect(status().isCreated()).andExpect(openApi().isValid(SPEC))
                .andExpect(jsonPath("$.status").value("PLACED"))
                .andExpect(jsonPath("$.holdType").value("FREEZE"))
                .andExpect(jsonPath("$.reason").value("Sanctions hit REF-100"))
                .andExpect(jsonPath("$.expiresAt").doesNotExist())
                .andReturn();
        String freezeHoldId = com.jayway.jsonpath.JsonPath.read(placed.getResponse().getContentAsString(), "$.holdId");

        // Available balance is reduced while ledger balance remains unchanged
        mvc.perform(get("/api/v1/accounts/" + SATISH_EVERYDAY + "/balance").with(satish()))
                .andExpect(status().isOk()).andExpect(openApi().isValid(SPEC))
                .andExpect(jsonPath("$.balance.amountMinor").value(500000))
                .andExpect(jsonPath("$.availableBalance.amountMinor").value(475000));

        // Standard release, release-by-key, capture, extend, and sweep-expired never lift a FREEZE hold
        mvc.perform(post("/api/v1/holds/" + freezeHoldId + ":release").with(service()).header("Idempotency-Key", "freeze-rel-1"))
                .andExpect(status().isConflict()).andExpect(openApi().isValid(SPEC))
                .andExpect(jsonPath("$.code").value("FREEZE_HOLD_REQUIRES_REVIEW"));
        mvc.perform(post("/api/v1/holds:release-by-key").with(service()).header("Idempotency-Key", "freeze-relkey-1")
                        .contentType(MediaType.APPLICATION_JSON).content("{\"holdKey\":\"freeze-k-1\"}"))
                .andExpect(status().isConflict()).andExpect(openApi().isValid(SPEC))
                .andExpect(jsonPath("$.code").value("FREEZE_HOLD_REQUIRES_REVIEW"));
        mvc.perform(post("/api/v1/holds/" + freezeHoldId + ":capture").with(service()).header("Idempotency-Key", "freeze-cap-1")
                        .contentType(MediaType.APPLICATION_JSON).content("{\"creditAccountId\":\"" + ROHAN_EVERYDAY + "\"}"))
                .andExpect(status().isConflict()).andExpect(openApi().isValid(SPEC))
                .andExpect(jsonPath("$.code").value("FREEZE_HOLD_REQUIRES_REVIEW"));
        mvc.perform(post("/api/v1/holds/" + freezeHoldId + ":extend").with(service()).header("Idempotency-Key", "freeze-ext-1")
                        .contentType(MediaType.APPLICATION_JSON).content("{\"expiresAt\":\"2099-01-01T00:00:00Z\"}"))
                .andExpect(status().isConflict()).andExpect(openApi().isValid(SPEC))
                .andExpect(jsonPath("$.code").value("FREEZE_HOLD_REQUIRES_REVIEW"));
        mvc.perform(post("/api/v1/holds:sweep-expired").with(service()).header("Idempotency-Key", "freeze-sweep-1"))
                .andExpect(status().isOk()).andExpect(openApi().isValid(SPEC))
                .andExpect(jsonPath("$.sweptCount").value(0));

        // Same creator/maker cannot perform the reviewed release (four-eyes enforced)
        String releaseBody = """
                {"reviewReference":"COMP-2026-42","reason":"False positive confirmed"}""";
        mvc.perform(post("/api/v1/holds/" + freezeHoldId + ":reviewed-release").with(maker)
                        .header("Idempotency-Key", "freeze-rev-same")
                        .contentType(MediaType.APPLICATION_JSON).content(releaseBody))
                .andExpect(status().isUnprocessableEntity()).andExpect(openApi().isValid(SPEC))
                .andExpect(jsonPath("$.code").value("FOUR_EYES_REQUIRED"));

        // Distinct checker lifts the freeze hold
        mvc.perform(post("/api/v1/holds/" + freezeHoldId + ":reviewed-release").with(checker)
                        .header("Idempotency-Key", "freeze-rev-ok")
                        .contentType(MediaType.APPLICATION_JSON).content(releaseBody))
                .andExpect(status().isOk()).andExpect(openApi().isValid(SPEC))
                .andExpect(jsonPath("$.status").value("RELEASED"))
                .andExpect(jsonPath("$.holdType").value("FREEZE"))
                .andExpect(jsonPath("$.reviewedBy").value("checker-1"))
                .andExpect(jsonPath("$.reviewedAt").isNotEmpty());

        // Idempotent replay succeeds without duplicating audit/outbox rows
        mvc.perform(post("/api/v1/holds/" + freezeHoldId + ":reviewed-release").with(checker)
                        .header("Idempotency-Key", "freeze-rev-ok")
                        .contentType(MediaType.APPLICATION_JSON).content(releaseBody))
                .andExpect(status().isOk()).andExpect(header().string("Idempotency-Replayed", "true"))
                .andExpect(openApi().isValid(SPEC));

        // Funds are available again
        mvc.perform(get("/api/v1/accounts/" + SATISH_EVERYDAY + "/balance").with(satish()))
                .andExpect(status().isOk()).andExpect(openApi().isValid(SPEC))
                .andExpect(jsonPath("$.availableBalance.amountMinor").value(500000));

        // Both placement and reviewed release are recorded in led_hold_audit and exposed via /audits
        mvc.perform(get("/api/v1/holds/" + freezeHoldId + "/audits").with(checker))
                .andExpect(status().isOk()).andExpect(openApi().isValid(SPEC))
                .andExpect(jsonPath("$.holdId").value(freezeHoldId))
                .andExpect(jsonPath("$.data.length()").value(2))
                .andExpect(jsonPath("$.data[0].action").value("FREEZE_PLACED"))
                .andExpect(jsonPath("$.data[0].actor").value("analyst-1"))
                .andExpect(jsonPath("$.data[1].action").value("FREEZE_RELEASED"))
                .andExpect(jsonPath("$.data[1].actor").value("checker-1"));

        assertThat(jdbc.sql("SELECT count(*) FROM led_hold_audit WHERE hold_id = ?").params(freezeHoldId)
                .query(Integer.class).single()).isEqualTo(2);
        assertThat(jdbc.sql("SELECT count(*) FROM led_outbox WHERE event_type = 'ledger.hold.frozen.v1'")
                .query(Integer.class).single()).isEqualTo(1);
        assertThat(jdbc.sql("SELECT count(*) FROM led_outbox WHERE event_type = 'ledger.hold.freeze-released.v1'")
                .query(Integer.class).single()).isEqualTo(1);

        // Reviewed release is refused on a standard PAYMENT hold
        String paymentHoldId = hold("pay-k-1", SATISH_EVERYDAY, 10000);
        mvc.perform(post("/api/v1/holds/" + paymentHoldId + ":reviewed-release").with(checker)
                        .header("Idempotency-Key", "pay-rev-1")
                        .contentType(MediaType.APPLICATION_JSON).content(releaseBody))
                .andExpect(status().isConflict()).andExpect(openApi().isValid(SPEC))
                .andExpect(jsonPath("$.code").value("HOLD_STATE_CONFLICT"));
    }
}
