package com.horus.bap.paymenthubacl;

import static com.atlassian.oai.validator.mockmvc.OpenApiValidationMatchers.openApi;
import static org.assertj.core.api.Assertions.assertThat;
import static org.awaitility.Awaitility.await;
import static org.springframework.security.test.web.servlet.request.SecurityMockMvcRequestPostProcessors.jwt;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.header;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import com.jayway.jsonpath.JsonPath;
import java.time.Duration;
import java.util.List;
import java.util.UUID;
import java.util.concurrent.atomic.AtomicInteger;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.test.context.TestConfiguration;
import org.springframework.boot.webmvc.test.autoconfigure.AutoConfigureMockMvc;
import org.springframework.context.annotation.Bean;
import org.springframework.http.MediaType;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.security.core.authority.SimpleGrantedAuthority;
import org.springframework.security.oauth2.jwt.JwtDecoder;
import org.springframework.test.context.ActiveProfiles;
import org.springframework.test.context.DynamicPropertyRegistry;
import org.springframework.test.context.DynamicPropertySource;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.ResultActions;
import org.springframework.test.web.servlet.ResultMatcher;
import org.springframework.test.web.servlet.request.RequestPostProcessor;
import org.testcontainers.postgresql.PostgreSQLContainer;

/**
 * GIRO direct-debit mandates of the {@code simulated} hub (#313, #314) against a real PostgreSQL and both contracts: the hub
 * contract {@code payment-hub-acl.yaml} 1.1.0 and the simulator control {@code simulator-control.yaml}. Satish (C-1001) gets an
 * eDDA request from Harbour Life Insurance for at most SGD 500 a collection, approves it at SGD 300, lowers it, cancels it, and the
 * next collection is refused. Each test is its own tenant, so the in-memory hubs never share state.
 */
@SpringBootTest(properties = {
        "horus.events.relay-enabled=false", "spring.kafka.admin.fail-fast=false",
        "acl.payment-hub.backend=simulated", "acl.payment-hub.simulated.control-enabled=true",
        "acl.payment-hub.simulated.step-delay=50ms"})
@AutoConfigureMockMvc
@ActiveProfiles("simulator")
class GiroMandateTest {

    static final PostgreSQLContainer POSTGRES = new PostgreSQLContainer("postgres:17-alpine");

    static {
        POSTGRES.start();
    }

    @DynamicPropertySource
    static void props(DynamicPropertyRegistry r) {
        r.add("spring.datasource.url", () -> POSTGRES.getJdbcUrl() + "&currentSchema=payment_hub");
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

    static final String HUB = "../../libs/adapter-sdk/api/payment-hub-acl.yaml";
    static final String CONTROL = "api/simulator-control.yaml";
    static final Duration WAIT = Duration.ofSeconds(10);
    static final AtomicInteger SEQ = new AtomicInteger();

    @Autowired MockMvc mvc;
    @Autowired JdbcClient jdbc;

    String tenant;

    @BeforeEach
    void freshBank() {
        tenant = "bank-g" + SEQ.incrementAndGet() + "-" + UUID.randomUUID().toString().substring(0, 6);
    }

    static ResultMatcher hub() {
        return openApi().isValid(HUB);
    }

    static ResultMatcher control() {
        return openApi().isValid(CONTROL);
    }

    static RequestPostProcessor payments(String tenant) {
        return jwt().jwt(j -> j.claim("tenant_id", tenant)).authorities(new SimpleGrantedAuthority("SCOPE_svc:payment-hub-acl.write"),
                new SimpleGrantedAuthority("SCOPE_svc:payment-hub-acl.read"));
    }

    static RequestPostProcessor operator(String tenant) {
        return jwt().jwt(j -> j.claim("tenant_id", tenant)).authorities(new SimpleGrantedAuthority("SCOPE_svc:payment-hub-acl.simulate"));
    }

    /** Harbour Life Insurance asks Satish for a direct debit of at most SGD 500 a collection. */
    String raise(long ttlSeconds) throws Exception {
        String ttl = ttlSeconds > 0 ? ",\"requestTtlSeconds\":" + ttlSeconds : "";
        String json = mvc.perform(post("/hub/v1/simulator/mandate-requests").with(operator(tenant)).contentType(MediaType.APPLICATION_JSON)
                .content("""
                        {"customerId":"C-1001","accountId":"100-200001-1","billerId":"B-INS-0042","billerName":"Harbour Life Insurance",
                         "billerReference":"POL-8841","requestedLimit":{"currency":"SGD","amountMinor":50000}%s}""".formatted(ttl)))
                .andExpect(status().isCreated()).andExpect(control()).andReturn().getResponse().getContentAsString();
        return JsonPath.read(json, "$.mandateId");
    }

    String raise() throws Exception {
        return raise(0);
    }

    ResultActions write(String id, String verb, String key, String customer, Long limitMinor) throws Exception {
        String body = limitMinor == null ? "{\"customerId\":\"%s\"}".formatted(customer)
                : "{\"customerId\":\"%s\",\"perDebitLimit\":{\"currency\":\"SGD\",\"amountMinor\":%d}%s}".formatted(customer, limitMinor,
                        verb.equals("set-limit") ? ",\"stepUpReference\":\"su-1\"" : "");
        return mvc.perform(post("/hub/v1/mandates/" + id + ":" + verb).with(payments(tenant)).header("Idempotency-Key", key)
                .contentType(MediaType.APPLICATION_JSON).content(body)).andExpect(hub());
    }

    ResultActions read(String id, String customer) throws Exception {
        return mvc.perform(get("/hub/v1/mandates/" + id).param("customerId", customer).with(payments(tenant))).andExpect(hub());
    }

    ResultActions debit(String id, long minor, String debitId) throws Exception {
        String did = debitId == null ? "" : ",\"debitId\":\"" + debitId + "\"";
        return mvc.perform(post("/hub/v1/simulator/debits").with(operator(tenant)).contentType(MediaType.APPLICATION_JSON)
                .content("{\"mandateId\":\"%s\",\"amount\":{\"currency\":\"SGD\",\"amountMinor\":%d}%s}".formatted(id, minor, did)))
                .andExpect(status().isOk()).andExpect(control());
    }

    List<String> events() {
        return jdbc.sql("SELECT event_type FROM pha_outbox WHERE tenant_id = ? ORDER BY created_at, id").param(tenant)
                .query(String.class).list();
    }

    void awaitEvents(String... types) {
        await().atMost(WAIT).untilAsserted(() -> assertThat(events()).containsExactly(types));
    }

    String payload(String type, int nth) {
        return jdbc.sql("SELECT payload::text FROM pha_outbox WHERE tenant_id = ? AND event_type = ? ORDER BY created_at, id")
                .params(tenant, type).query(String.class).list().get(nth).replace("\": ", "\":");
    }

    static final String REQUESTED = "payment-hub.mandate.requested.v1";
    static final String CHANGED = "payment-hub.mandate.changed.v1";
    static final String DEBIT = "payment-hub.debit.advised.v1";

    // ---- #313 -----------------------------------------------------------------------------------------------------------

    @Test
    void satishApprovesAtSgd300AndTheHubEnforcesIt() throws Exception {
        String id = raise();
        awaitEvents(REQUESTED);
        assertThat(payload(REQUESTED, 0)).contains("\"billerName\"").doesNotContain("Satish").contains("\"requestedLimit\"");

        write(id, "approve", "k-approve-1", "C-1001", 30000L).andExpect(status().isOk())
                .andExpect(jsonPath("$.status").value("ACTIVE")).andExpect(jsonPath("$.version").value(2))
                .andExpect(jsonPath("$.perDebitLimit.amountMinor").value(30000))
                .andExpect(jsonPath("$.requestedLimit.amountMinor").value(50000));
        awaitEvents(REQUESTED, CHANGED);
        assertThat(payload(CHANGED, 0)).contains("\"change\":\"APPROVED\"").contains("\"changedBy\":\"CUSTOMER\"");

        debit(id, 12000, "DBT-1").andExpect(jsonPath("$.outcome").value("ACCEPTED"));
        debit(id, 40000, "DBT-2").andExpect(jsonPath("$.outcome").value("REFUSED")).andExpect(jsonPath("$.reasonCode").value("LIMIT_EXCEEDED"))
                .andExpect(jsonPath("$.isoReasonCode").value("AM14"));
        awaitEvents(REQUESTED, CHANGED, DEBIT, DEBIT);
        assertThat(payload(DEBIT, 0)).contains("\"outcome\":\"ACCEPTED\"").contains("\"valueDate\"");

        mvc.perform(get("/hub/v1/mandates").param("customerId", "C-1001").with(payments(tenant))).andExpect(hub())
                .andExpect(status().isOk()).andExpect(jsonPath("$.mandates[0].mandateId").value(id));
    }

    @Test
    void theLimitCannotExceedTheOrganisationsRequest() throws Exception {
        String id = raise();
        write(id, "approve", "k-over", "C-1001", 60000L).andExpect(status().isUnprocessableEntity())
                .andExpect(jsonPath("$.code").value("MANDATE_LIMIT_EXCEEDS_REQUEST"));
        read(id, "C-1001").andExpect(jsonPath("$.status").value("PENDING_APPROVAL"));

        write(id, "approve", "k-ok", "C-1001", 30000L).andExpect(status().isOk());
        write(id, "set-limit", "k-raise", "C-1001", 60000L).andExpect(status().isUnprocessableEntity())
                .andExpect(jsonPath("$.code").value("MANDATE_LIMIT_EXCEEDS_REQUEST"));
        write(id, "set-limit", "k-raise-max", "C-1001", 50000L).andExpect(status().isOk())
                .andExpect(jsonPath("$.perDebitLimit.amountMinor").value(50000)).andExpect(jsonPath("$.version").value(3));
    }

    @Test
    void raisingTheLimitNeedsTheStepUpReferenceAndLoweringDoesNot() throws Exception {
        String id = raise();
        write(id, "approve", "k1", "C-1001", 30000L).andExpect(status().isOk());
        String noProof = "{\"customerId\":\"C-1001\",\"perDebitLimit\":{\"currency\":\"SGD\",\"amountMinor\":%d}}";
        mvc.perform(post("/hub/v1/mandates/" + id + ":set-limit").with(payments(tenant)).header("Idempotency-Key", "k-up")
                .contentType(MediaType.APPLICATION_JSON).content(noProof.formatted(40000))).andExpect(hub()).andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.code").value("VALIDATION_FAILED"));
        read(id, "C-1001").andExpect(jsonPath("$.perDebitLimit.amountMinor").value(30000));
        mvc.perform(post("/hub/v1/mandates/" + id + ":set-limit").with(payments(tenant)).header("Idempotency-Key", "k-down")
                .contentType(MediaType.APPLICATION_JSON).content(noProof.formatted(20000))).andExpect(hub()).andExpect(status().isOk());
    }

    static RequestPostProcessor bank(String tenant) {
        return jwt().jwt(j -> j.claim("tenant_id", tenant)).authorities(new SimpleGrantedAuthority("SCOPE_svc:payment-hub-acl.account-state"));
    }

    ResultActions accountState(String key, String state, Long version) throws Exception {
        String v = version == null ? "" : ",\"stateVersion\":" + version;
        return mvc.perform(post("/hub/v1/mandates:apply-account-state").with(bank(tenant)).header("Idempotency-Key", key)
                .contentType(MediaType.APPLICATION_JSON).content("{\"accountId\":\"100-200001-1\",\"accountState\":\"" + state + "\"" + v + "}"));
    }

    @Test
    void aFrozenAccountSuspendsItsMandatesAndRefusesDebitsAndResumingTouchesOnlyThose() throws Exception {
        String id = raise();
        String pending = raise();
        write(id, "approve", "k1", "C-1001", 30000L).andExpect(status().isOk());
        accountState("a1", "FROZEN", 1L).andExpect(hub()).andExpect(status().isOk()).andExpect(jsonPath("$.affected").value(1))
                .andExpect(jsonPath("$.mandateIds[0]").value(id));
        read(id, "C-1001").andExpect(jsonPath("$.suspended").value(true)).andExpect(jsonPath("$.status").value("ACTIVE"));
        debit(id, 100, "DBT-F").andExpect(jsonPath("$.reasonCode").value("NO_MANDATE"));
        accountState("a1", "FROZEN", 1L).andExpect(status().isOk()).andExpect(header().string("Idempotency-Replayed", "true"));
        accountState("a2", "ACTIVE", 2L).andExpect(status().isOk()).andExpect(jsonPath("$.affected").value(1));
        read(id, "C-1001").andExpect(jsonPath("$.suspended").doesNotExist());
        debit(id, 100, "DBT-R").andExpect(jsonPath("$.outcome").value("ACCEPTED"));
        read(pending, "C-1001").andExpect(jsonPath("$.status").value("PENDING_APPROVAL"));
        assertThat(payload(CHANGED, 1)).contains("\"change\":\"SUSPENDED\"").contains("\"suspended\":true");
    }

    @Test
    void aMandateApprovedOnAFrozenAccountStartsSuspendedAndResumesWithTheAccount() throws Exception {
        String id = raise();
        accountState("f1", "FROZEN", 1L).andExpect(status().isOk()).andExpect(jsonPath("$.affected").value(0));
        write(id, "approve", "k-frozen", "C-1001", 30000L).andExpect(status().isOk()).andExpect(jsonPath("$.suspended").value(true));
        debit(id, 100, "DBT-FA").andExpect(jsonPath("$.reasonCode").value("NO_MANDATE"));
        accountState("f2", "ACTIVE", 2L).andExpect(status().isOk()).andExpect(jsonPath("$.affected").value(1));
        read(id, "C-1001").andExpect(jsonPath("$.suspended").doesNotExist());
        debit(id, 100, "DBT-FB").andExpect(jsonPath("$.outcome").value("ACCEPTED"));
    }

    @Test
    void stateVersionIsRequired() throws Exception {
        mvc.perform(post("/hub/v1/mandates:apply-account-state").with(bank(tenant)).header("Idempotency-Key", "nv")
                .contentType(MediaType.APPLICATION_JSON).content("{\"accountId\":\"100-200001-1\",\"accountState\":\"FROZEN\"}"))
                .andExpect(status().isBadRequest());
    }

    @Test
    void aDelayedFrozenCannotOverrideALaterActiveAndAClosedAccountCancelsTheMandate() throws Exception {
        String id = raise();
        write(id, "approve", "k1", "C-1001", 30000L).andExpect(status().isOk());
        accountState("a1", "ACTIVE", 5L).andExpect(status().isOk()).andExpect(jsonPath("$.affected").value(0));
        accountState("a0", "FROZEN", 4L).andExpect(status().isConflict()).andExpect(jsonPath("$.code").value("ACCOUNT_STATE_STALE"));
        read(id, "C-1001").andExpect(jsonPath("$.suspended").doesNotExist());
        accountState("a9", "CLOSED", 6L).andExpect(status().isOk()).andExpect(jsonPath("$.affected").value(1));
        read(id, "C-1001").andExpect(jsonPath("$.status").value("CANCELLED")).andExpect(jsonPath("$.endedBy").value("BANK"));
        mvc.perform(post("/hub/v1/mandates:apply-account-state").with(payments(tenant)).header("Idempotency-Key", "x")
                .contentType(MediaType.APPLICATION_JSON).content("{\"accountId\":\"100-200001-1\",\"accountState\":\"FROZEN\",\"stateVersion\":9}"))
                .andExpect(status().isForbidden());
    }

    @Test
    void aLowerLimitAppliesToTheNextCollection() throws Exception {
        String id = raise();
        write(id, "approve", "k1", "C-1001", 30000L).andExpect(status().isOk());
        write(id, "set-limit", "k2", "C-1001", 20000L).andExpect(status().isOk()).andExpect(jsonPath("$.version").value(3));
        debit(id, 25000, "DBT-LOW").andExpect(jsonPath("$.reasonCode").value("LIMIT_EXCEEDED"));
        debit(id, 20000, "DBT-AT").andExpect(jsonPath("$.outcome").value("ACCEPTED"));
        awaitEvents(REQUESTED, CHANGED, CHANGED, DEBIT, DEBIT);
        assertThat(payload(CHANGED, 1)).contains("\"change\":\"LIMIT_CHANGED\"").contains("\"status\":\"ACTIVE\"");
    }

    @Test
    void rejectingEndsTheRequestAndTheBillerCollectsNothing() throws Exception {
        String id = raise();
        write(id, "reject", "k-rej", "C-1001", null).andExpect(status().isOk()).andExpect(jsonPath("$.status").value("REJECTED"))
                .andExpect(jsonPath("$.endedBy").value("CUSTOMER"));
        write(id, "reject", "k-rej-2", "C-1001", null).andExpect(status().isOk()); // a repeat is a no-op
        write(id, "approve", "k-late", "C-1001", 30000L).andExpect(status().isConflict())
                .andExpect(jsonPath("$.code").value("MANDATE_STATE_CONFLICT"));
        debit(id, 10000, "DBT-R").andExpect(jsonPath("$.reasonCode").value("NO_MANDATE")).andExpect(jsonPath("$.isoReasonCode").value("MD01"));
        awaitEvents(REQUESTED, CHANGED, DEBIT); // the repeat advised nothing
    }

    @Test
    void aRequestNobodyAnswersLapsesToExpiredAndCannotBeApproved() throws Exception {
        String id = raise(1);
        awaitEvents(REQUESTED, CHANGED);
        assertThat(payload(CHANGED, 0)).contains("\"change\":\"EXPIRED\"").contains("\"changedBy\":\"EXPIRY\"");
        write(id, "approve", "k-after", "C-1001", 30000L).andExpect(status().isUnprocessableEntity())
                .andExpect(jsonPath("$.code").value("MANDATE_REQUEST_EXPIRED"));
        read(id, "C-1001").andExpect(jsonPath("$.status").value("EXPIRED")).andExpect(jsonPath("$.endedBy").value("EXPIRY"));
        debit(id, 100, "DBT-E").andExpect(jsonPath("$.reasonCode").value("NO_MANDATE"));
    }

    @Test
    void anActiveMandateNeverLapses() throws Exception {
        String id = raise(2);
        write(id, "approve", "k-a", "C-1001", 30000L).andExpect(status().isOk());
        Thread.sleep(2500);
        read(id, "C-1001").andExpect(jsonPath("$.status").value("ACTIVE"));
        debit(id, 10000, "DBT-STILL").andExpect(jsonPath("$.outcome").value("ACCEPTED"));
    }

    // ---- #314 -----------------------------------------------------------------------------------------------------------

    @Test
    void aCancelledMandateRefusesTheNextCollectionAndTheCancelIsIdempotent() throws Exception {
        String id = raise();
        write(id, "approve", "k1", "C-1001", 30000L).andExpect(status().isOk());
        write(id, "cancel", "k-cancel", "C-1001", null).andExpect(status().isOk()).andExpect(jsonPath("$.status").value("CANCELLED"))
                .andExpect(header().string("Idempotency-Replayed", "false"));
        write(id, "cancel", "k-cancel", "C-1001", null).andExpect(status().isOk()).andExpect(header().string("Idempotency-Replayed", "true"))
                .andExpect(jsonPath("$.status").value("CANCELLED"));
        write(id, "cancel", "k-cancel-again", "C-1001", null).andExpect(status().isOk()); // another key: a business no-op
        debit(id, 12000, "DBT-C").andExpect(jsonPath("$.outcome").value("REFUSED")).andExpect(jsonPath("$.reasonCode").value("NO_MANDATE"));
        awaitEvents(REQUESTED, CHANGED, CHANGED, DEBIT);
        assertThat(payload(CHANGED, 1)).contains("\"change\":\"CANCELLED\"");
    }

    @Test
    void theSameKeyWithAnotherLimitIsRefusedAsAMismatch() throws Exception {
        String id = raise();
        write(id, "approve", "k-same", "C-1001", 30000L).andExpect(status().isOk());
        write(id, "approve", "k-same", "C-1001", 20000L).andExpect(status().isUnprocessableEntity())
                .andExpect(jsonPath("$.code").value("IDEMPOTENCY_KEY_REUSE_MISMATCH"));
    }

    @Test
    void approvingAnActiveMandateWithAnotherLimitIsAConflictSoAReplayCannotWidenIt() throws Exception {
        String id = raise();
        write(id, "approve", "k1", "C-1001", 30000L).andExpect(status().isOk());
        write(id, "approve", "k2", "C-1001", 30000L).andExpect(status().isOk()); // same limit, new key: a no-op
        write(id, "approve", "k3", "C-1001", 40000L).andExpect(status().isConflict()).andExpect(jsonPath("$.code").value("MANDATE_STATE_CONFLICT"));
        read(id, "C-1001").andExpect(jsonPath("$.perDebitLimit.amountMinor").value(30000));
    }

    @Test
    void aBillerCancelIsAdvisedWithItsActor() throws Exception {
        String id = raise();
        write(id, "approve", "k1", "C-1001", 30000L).andExpect(status().isOk());
        mvc.perform(post("/hub/v1/simulator/mandates/" + id + ":biller-cancel").with(operator(tenant))).andExpect(status().isNoContent());
        awaitEvents(REQUESTED, CHANGED, CHANGED);
        assertThat(payload(CHANGED, 1)).contains("\"changedBy\":\"BILLER\"").contains("\"status\":\"CANCELLED\"");
        mvc.perform(post("/hub/v1/simulator/mandates/" + id + ":biller-cancel").with(operator(tenant))).andExpect(status().isNoContent());
        debit(id, 100, "DBT-B").andExpect(jsonPath("$.reasonCode").value("NO_MANDATE"));
    }

    @Test
    void aRepeatedDebitIdIsOneAdviceAndTheFirstAnswer() throws Exception {
        String id = raise();
        write(id, "approve", "k1", "C-1001", 30000L).andExpect(status().isOk());
        debit(id, 12000, "DBT-ONCE").andExpect(jsonPath("$.outcome").value("ACCEPTED"));
        debit(id, 12000, "DBT-ONCE").andExpect(jsonPath("$.outcome").value("ACCEPTED"));
        awaitEvents(REQUESTED, CHANGED, DEBIT);
    }

    @Test
    void anotherCustomersMandateIsNotFoundOnReadsAndWritesAndAnotherTenantsIsNotFound() throws Exception {
        String id = raise();
        read(id, "C-1002").andExpect(status().isNotFound()).andExpect(jsonPath("$.code").value("MANDATE_NOT_FOUND"));
        write(id, "approve", "k-x", "C-1002", 30000L).andExpect(status().isNotFound())
                .andExpect(jsonPath("$.code").value("MANDATE_NOT_FOUND"));
        write(id, "cancel", "k-y", "C-1002", null).andExpect(status().isNotFound());
        read(id, "C-1001").andExpect(jsonPath("$.status").value("PENDING_APPROVAL"));
        mvc.perform(get("/hub/v1/mandates/" + id).param("customerId", "C-1001").with(payments(tenant + "-other"))).andExpect(hub())
                .andExpect(status().isNotFound());
        mvc.perform(get("/hub/v1/mandates").param("customerId", "C-1002").with(payments(tenant))).andExpect(hub())
                .andExpect(jsonPath("$.mandates").isEmpty());
    }

    @Test
    void aMandateCannotBeApprovedWithoutALimit() throws Exception {
        String id = raise();
        mvc.perform(post("/hub/v1/mandates/" + id + ":approve").with(payments(tenant)).header("Idempotency-Key", "k-none")
                .contentType(MediaType.APPLICATION_JSON).content("{\"customerId\":\"C-1001\"}")).andExpect(status().isBadRequest());
    }

    @Test
    void listFiltersByStatusAndShowsWhatWasCancelledOrLapsed() throws Exception {
        String a = raise();
        String b = raise();
        write(a, "approve", "k1", "C-1001", 30000L).andExpect(status().isOk());
        write(a, "cancel", "k2", "C-1001", null).andExpect(status().isOk());
        mvc.perform(get("/hub/v1/mandates").param("customerId", "C-1001").with(payments(tenant))).andExpect(hub())
                .andExpect(jsonPath("$.mandates.length()").value(2)).andExpect(jsonPath("$.mandates[0].mandateId").value(b));
        mvc.perform(get("/hub/v1/mandates").param("customerId", "C-1001").param("status", "CANCELLED").with(payments(tenant)))
                .andExpect(hub()).andExpect(jsonPath("$.mandates.length()").value(1)).andExpect(jsonPath("$.mandates[0].mandateId").value(a));
    }
}
