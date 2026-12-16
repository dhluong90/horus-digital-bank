package com.horus.bap.customer;

import static com.atlassian.oai.validator.mockmvc.OpenApiValidationMatchers.openApi;
import static org.assertj.core.api.Assertions.assertThat;
import static org.springframework.security.test.web.servlet.request.SecurityMockMvcRequestPostProcessors.jwt;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.content;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.header;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import com.horus.bap.customer.application.port.out.NotificationPort;
import java.time.Instant;
import java.util.HashMap;
import java.util.Map;
import javax.sql.DataSource;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.test.context.TestConfiguration;
import org.springframework.boot.webmvc.test.autoconfigure.AutoConfigureMockMvc;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Primary;
import org.springframework.core.io.ClassPathResource;
import org.springframework.http.MediaType;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.jdbc.datasource.init.ResourceDatabasePopulator;
import org.springframework.security.core.authority.SimpleGrantedAuthority;
import org.springframework.security.oauth2.jwt.JwtDecoder;
import org.springframework.test.context.DynamicPropertyRegistry;
import org.springframework.test.context.DynamicPropertySource;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.request.RequestPostProcessor;
import org.testcontainers.postgresql.PostgreSQLContainer;

/** Customer service API tests backed by real PostgreSQL and Swagger Request Validator contract validation. */
@SpringBootTest(properties = {"horus.events.relay-enabled=false", "spring.kafka.admin.fail-fast=false", "customer.rescreen.hash-key=test-hash-key-NOT-A-SECRET"})
@AutoConfigureMockMvc
class CustomerApiTest {

    static final PostgreSQLContainer POSTGRES = new PostgreSQLContainer("postgres:17-alpine");

    static {
        POSTGRES.start();
    }

    @DynamicPropertySource
    static void props(DynamicPropertyRegistry r) {
        r.add("spring.datasource.url", () -> POSTGRES.getJdbcUrl() + "&currentSchema=customer");
        r.add("spring.datasource.username", POSTGRES::getUsername);
        r.add("spring.datasource.password", POSTGRES::getPassword);
        r.add("spring.flyway.locations", () -> "classpath:db/migration,classpath:db/seed");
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
        FakeNotify fakeNotify() {
            return new FakeNotify();
        }
    }

    static class FakeNotify implements NotificationPort {
        boolean down;
        int sendCalls;
        final Map<String, NotificationReceipt> byKey = new HashMap<>();

        void reset() {
            down = false;
            sendCalls = 0;
            byKey.clear();
        }

        @Override
        public NotificationReceipt send(String key, NotificationCommand command) {
            if (down) {
                throw new NotifyUnavailableException("notify unavailable", null);
            }
            sendCalls++;
            return byKey.computeIfAbsent(key, k -> new NotificationReceipt(
                    "NTF-%06d".formatted(byKey.size() + 1), "SENT", Instant.parse("2026-12-01T09:00:00Z")));
        }
    }

    static final String SPEC = "api/openapi.yaml";

    @Autowired MockMvc mvc;
    @Autowired JdbcClient jdbc;
    @Autowired DataSource dataSource;
    @Autowired FakeNotify fakeNotify;

    @BeforeEach
    void reset() {
        fakeNotify.reset();
        jdbc.sql("TRUNCATE cus_alert, cus_payee, cus_account_relationship, cus_party, cus_idempotency, cus_outbox CASCADE").update();
        jdbc.sql("""
                INSERT INTO cus_party (tenant_id, party_id, full_name, status, kyc_state, segment, restricted, channel)
                VALUES
                  ('bank-a', 'C-1001', 'Satish Kumar', 'ACTIVE', 'CURRENT', 'PRESTIGE', false, 'PWA'),
                  ('bank-a', 'C-1003', 'Restricted Party', 'ACTIVE', 'EXPIRED', 'BASIC_ONLY', false, 'PWA'),
                  ('bank-b', 'C-1001', 'Other Tenant Party', 'ACTIVE', 'CURRENT', 'RETAIL', false, 'API')
                """).update();
        // restricted and suspended through holds: the database derives the flags
        jdbc.sql("""
                INSERT INTO cus_party_hold (tenant_id, hold_id, party_id, kind, source_type, source_id, status, actor_type, placed_by, placed_at)
                VALUES ('bank-a', 'hld-t1', 'C-1003', 'RESTRICT', 'LEGACY', 'C-1003', 'ACTIVE', 'SYSTEM', 'test', now()),
                       ('bank-a', 'hld-t2', 'C-1003', 'SUSPEND', 'LEGACY', 'C-1003', 'ACTIVE', 'SYSTEM', 'test', now())
                """).update();
        jdbc.sql("""
                INSERT INTO cus_account_relationship (tenant_id, party_id, account_id, relationship_type, mandate_type, can_debit)
                VALUES
                  ('bank-a', 'C-1001', '100-200001-1', 'OWNER', 'SINGLE', true),
                  ('bank-a', 'C-1001', '100-200002-9', 'JOINT_OWNER', 'JOINT_ALL', false)
                """).update();
    }

    static RequestPostProcessor reader(String tenant) {
        return jwt().jwt(j -> j.claim("tenant_id", tenant)).authorities(
                new SimpleGrantedAuthority("SCOPE_svc:customer.read"));
    }

    /** customer-bff's service token acting for {@code customer} through {@code X-Customer-Id} (svc:on-behalf). */
    static RequestPostProcessor bffFor(String tenant, String customer) {
        RequestPostProcessor token = jwt().jwt(j -> j.claim("tenant_id", tenant)).authorities(
                new SimpleGrantedAuthority("SCOPE_svc:customer.read"), new SimpleGrantedAuthority("SCOPE_svc:on-behalf"));
        return request -> {
            request.addHeader("X-Customer-Id", customer);
            return token.postProcessRequest(request);
        };
    }

    @Test
    void returnsPartyStatusKycStateAndSegmentForSeededParty() throws Exception {
        mvc.perform(get("/api/v1/parties/C-1001/payment-facts").with(reader("bank-a")))
                .andExpect(status().isOk()).andExpect(openApi().isValid(SPEC))
                .andExpect(jsonPath("$.partyId").value("C-1001"))
                .andExpect(jsonPath("$.status").value("ACTIVE"))
                .andExpect(jsonPath("$.kycState").value("CURRENT"))
                .andExpect(jsonPath("$.segment").value("PRESTIGE"))
                .andExpect(jsonPath("$.restricted").value(false))
                .andExpect(jsonPath("$.channel").value("PWA"));

        mvc.perform(get("/api/v1/parties/C-1003/payment-facts").with(reader("bank-a")))
                .andExpect(status().isOk()).andExpect(openApi().isValid(SPEC))
                .andExpect(jsonPath("$.status").value("SUSPENDED"))
                .andExpect(jsonPath("$.kycState").value("EXPIRED"))
                .andExpect(jsonPath("$.segment").value("BASIC_ONLY"))
                .andExpect(jsonPath("$.restricted").value(true));

        mvc.perform(get("/api/v1/parties/C-1001/payment-facts").with(reader("bank-b")))
                .andExpect(status().isOk()).andExpect(openApi().isValid(SPEC))
                .andExpect(jsonPath("$.segment").value("RETAIL"))
                .andExpect(jsonPath("$.channel").value("API"));
    }

    @Test
    void unknownPartyOrWrongTenantReturns404() throws Exception {
        mvc.perform(get("/api/v1/parties/C-9999/payment-facts").with(reader("bank-a")))
                .andExpect(status().isNotFound()).andExpect(openApi().isValid(SPEC))
                .andExpect(jsonPath("$.code").value("PARTY_NOT_FOUND"));
    }

    @Test
    void missingScopeIsForbidden() throws Exception {
        var noScope = jwt().jwt(j -> j.claim("tenant_id", "bank-a"));
        mvc.perform(get("/api/v1/parties/C-1001/payment-facts").with(noScope))
                .andExpect(status().isForbidden());
    }

    @Test
    void returnsAccountRelationshipMandateAndNegativeResultWhenUnlinked() throws Exception {
        mvc.perform(get("/api/v1/parties/C-1001/account-relationships/100-200001-1").with(reader("bank-a")))
                .andExpect(status().isOk()).andExpect(openApi().isValid(SPEC))
                .andExpect(jsonPath("$.linked").value(true))
                .andExpect(jsonPath("$.relationshipType").value("OWNER"))
                .andExpect(jsonPath("$.mandateType").value("SINGLE"))
                .andExpect(jsonPath("$.canDebit").value(true));

        mvc.perform(get("/api/v1/parties/C-1001/account-relationships/100-200002-9").with(reader("bank-a")))
                .andExpect(status().isOk()).andExpect(openApi().isValid(SPEC))
                .andExpect(jsonPath("$.linked").value(true))
                .andExpect(jsonPath("$.relationshipType").value("JOINT_OWNER"))
                .andExpect(jsonPath("$.mandateType").value("JOINT_ALL"))
                .andExpect(jsonPath("$.canDebit").value(false));

        // Unlinked account returns clear negative answer
        mvc.perform(get("/api/v1/parties/C-1001/account-relationships/100-300001-5").with(reader("bank-a")))
                .andExpect(status().isOk()).andExpect(openApi().isValid(SPEC))
                .andExpect(jsonPath("$.linked").value(false))
                .andExpect(jsonPath("$.relationshipType").value("NONE"))
                .andExpect(jsonPath("$.mandateType").value("NONE"))
                .andExpect(jsonPath("$.canDebit").value(false));

        // Cross-tenant query is isolated
        mvc.perform(get("/api/v1/parties/C-1001/account-relationships/100-200001-1").with(reader("bank-b")))
                .andExpect(status().isOk()).andExpect(openApi().isValid(SPEC))
                .andExpect(jsonPath("$.linked").value(false))
                .andExpect(jsonPath("$.canDebit").value(false));
    }

    @Test
    void listsThePartysLinkedAccountsInTheTenantOfTheTokenOnly() throws Exception {
        mvc.perform(get("/api/v1/parties/C-1001/account-relationships").with(bffFor("bank-a", "C-1001")))
                .andExpect(status().isOk()).andExpect(openApi().isValid(SPEC))
                .andExpect(jsonPath("$.data.length()").value(2))
                .andExpect(jsonPath("$.data[0].accountId").value("100-200001-1"))
                .andExpect(jsonPath("$.data[1].accountId").value("100-200002-9"))
                .andExpect(jsonPath("$.data[0].linked").value(true));

        mvc.perform(get("/api/v1/parties/C-1001/account-relationships").with(bffFor("bank-b", "C-1001")))
                .andExpect(status().isOk()).andExpect(openApi().isValid(SPEC))
                .andExpect(jsonPath("$.data.length()").value(0));
    }

    @Test
    void anotherPartysAccountListIsRefusedAndSoIsACallerActingForNoCustomer() throws Exception {
        // Satish's session (C-1001) asks for the Restricted Party's list (C-1003).
        mvc.perform(get("/api/v1/parties/C-1003/account-relationships").with(bffFor("bank-a", "C-1001")))
                .andExpect(status().isForbidden()).andExpect(openApi().isValid(SPEC))
                .andExpect(jsonPath("$.code").value("CUSTOMER_MISMATCH"))
                .andExpect(jsonPath("$.data").doesNotExist());
        // A service token with the read scope but no customer context: fail closed.
        mvc.perform(get("/api/v1/parties/C-1001/account-relationships").with(reader("bank-a")))
                .andExpect(status().isForbidden()).andExpect(jsonPath("$.code").value("CUSTOMER_MISSING"));
        // X-Customer-Id without svc:on-behalf is ignored, so it cannot name a customer either.
        mvc.perform(get("/api/v1/parties/C-1001/account-relationships").with(reader("bank-a")).header("X-Customer-Id", "C-1001"))
                .andExpect(status().isForbidden()).andExpect(jsonPath("$.code").value("CUSTOMER_MISSING"));
    }

    @Test
    void theContactShowsTheMaskedMobileAndTheBankNameAndNeverTheFullNumber() throws Exception {
        jdbc.sql("UPDATE cus_party SET mobile = '+6591234567' WHERE tenant_id = 'bank-a' AND party_id = 'C-1001'").update();
        mvc.perform(get("/api/v1/parties/C-1001/contact").with(bffFor("bank-a", "C-1001")))
                .andExpect(status().isOk()).andExpect(openApi().isValid(SPEC))
                .andExpect(jsonPath("$.partyId").value("C-1001"))
                .andExpect(jsonPath("$.mobileMasked").value("+65 •••• 4567"))
                .andExpect(jsonPath("$.bankName").value("Harbour Bank"))
                .andExpect(content().string(org.hamcrest.Matchers.not(org.hamcrest.Matchers.containsString("91234567"))));
    }

    @Test
    void theContactOfAnotherPartyIsRefusedAndSoIsACallerActingForNoCustomer() throws Exception {
        jdbc.sql("UPDATE cus_party SET mobile = '+6598887777' WHERE tenant_id = 'bank-a' AND party_id = 'C-1003'").update();
        mvc.perform(get("/api/v1/parties/C-1003/contact").with(bffFor("bank-a", "C-1001")))
                .andExpect(status().isForbidden()).andExpect(openApi().isValid(SPEC))
                .andExpect(jsonPath("$.code").value("CUSTOMER_MISMATCH")).andExpect(jsonPath("$.mobileMasked").doesNotExist());
        mvc.perform(get("/api/v1/parties/C-1001/contact").with(reader("bank-a")))
                .andExpect(status().isForbidden()).andExpect(jsonPath("$.code").value("CUSTOMER_MISSING"));
    }

    @Test
    void aPartyWithNoNumberOnFileAnswers404AndAnotherTenantsPartyIsNotSeen() throws Exception {
        mvc.perform(get("/api/v1/parties/C-1001/contact").with(bffFor("bank-a", "C-1001")))
                .andExpect(status().isNotFound()).andExpect(openApi().isValid(SPEC)).andExpect(jsonPath("$.code").value("CONTACT_NOT_FOUND"));
        jdbc.sql("UPDATE cus_party SET mobile = '+6591234567' WHERE party_id = 'C-1001'").update();
        mvc.perform(get("/api/v1/parties/C-1001/contact").with(bffFor("bank-c", "C-1001")))
                .andExpect(status().isNotFound()).andExpect(jsonPath("$.code").value("PARTY_NOT_FOUND"));
    }

    @Test
    void demoSeedIsIdempotentAndReadableThroughApi() throws Exception {
        jdbc.sql("TRUNCATE cus_payee, cus_account_relationship, cus_party CASCADE").update();
        var populator = new ResourceDatabasePopulator(new ClassPathResource("db/seed/R__demo_seed.sql"));
        populator.execute(dataSource);
        populator.execute(dataSource);

        assertThat(jdbc.sql("SELECT count(*) FROM cus_party WHERE tenant_id = 'bank-a'").query(Integer.class).single())
                .isEqualTo(4);
        // One owner per seeded core account, the same owners as the simulated core (#393).
        assertThat(jdbc.sql("SELECT count(*) FROM cus_account_relationship WHERE tenant_id = 'bank-a'").query(Integer.class).single())
                .isEqualTo(6);
        assertThat(jdbc.sql("SELECT count(*) FROM cus_payee WHERE tenant_id = 'bank-a'").query(Integer.class).single())
                .isEqualTo(4);

        mvc.perform(get("/api/v1/parties/C-1001/payment-facts").with(reader("bank-a")))
                .andExpect(status().isOk()).andExpect(openApi().isValid(SPEC))
                .andExpect(jsonPath("$.fullName").value("Satish Kumar"))
                .andExpect(jsonPath("$.segment").value("PRESTIGE"));

        mvc.perform(get("/api/v1/parties/C-1001/account-relationships/100-200001-1").with(reader("bank-a")))
                .andExpect(status().isOk()).andExpect(openApi().isValid(SPEC))
                .andExpect(jsonPath("$.linked").value(true))
                .andExpect(jsonPath("$.mandateType").value("SINGLE"))
                .andExpect(jsonPath("$.canDebit").value(true));

        mvc.perform(get("/api/v1/parties/C-1001/payees").with(reader("bank-a")))
                .andExpect(status().isOk()).andExpect(openApi().isValid(SPEC))
                .andExpect(jsonPath("$.data.length()").value(3))
                .andExpect(jsonPath("$.data[0].payeeId").value("pye_01JD0000000000000000000001"))
                .andExpect(jsonPath("$.data[0].name").value("Rohan Nair (Everyday)"));

        mvc.perform(get("/api/v1/payees/pye_01JD0000000000000000000003/facts").with(bffFor("bank-a", "C-1001")))
                .andExpect(status().isOk()).andExpect(openApi().isValid(SPEC))
                .andExpect(jsonPath("$.proxyType").value("PAYNOW_MOBILE"))
                .andExpect(jsonPath("$.thirdParty").value(true))
                .andExpect(jsonPath("$.addedAt").value("2026-11-28T00:00:00Z"));

        mvc.perform(get("/api/v1/payees/pye_01JD0000000000000000000002/facts").with(bffFor("bank-a", "C-1001")))
                .andExpect(status().isOk()).andExpect(openApi().isValid(SPEC))
                .andExpect(jsonPath("$.thirdParty").value(false))
                .andExpect(jsonPath("$.addedAt").value("2026-10-01T00:00:00Z"));

        mvc.perform(get("/api/v1/payees/pye_01JD0000000000000000000003/facts").with(bffFor("bank-b", "C-1001")))
                .andExpect(status().isNotFound()).andExpect(openApi().isValid(SPEC))
                .andExpect(jsonPath("$.code").value("PAYEE_NOT_FOUND"));

        mvc.perform(get("/api/v1/payees/pye_01JD0000000000000000000003/facts")
                        .with(jwt().jwt(j -> j.claim("tenant_id", "bank-a"))))
                .andExpect(status().isForbidden());

        // A payee that belongs to another customer is the same 404 as a missing id.
        mvc.perform(get("/api/v1/payees/pye_01JD0000000000000000000003/facts").with(bffFor("bank-a", "C-1002")))
                .andExpect(status().isNotFound()).andExpect(openApi().isValid(SPEC))
                .andExpect(jsonPath("$.code").value("PAYEE_NOT_FOUND"));

        mvc.perform(get("/api/v1/payees/pye_01JD0000000000000000000003/facts").with(reader("bank-a")))
                .andExpect(status().isForbidden());

        mvc.perform(get("/api/v1/payees/pye_01JD0000000000000000999999/facts").with(bffFor("bank-a", "C-1001")))
                .andExpect(status().isNotFound()).andExpect(openApi().isValid(SPEC))
                .andExpect(jsonPath("$.code").value("PAYEE_NOT_FOUND"));
    }

    @Test
    void alertDeliveryRecordsAlertOutboxOnceEvenWhenRepeated() throws Exception {
        var writer = jwt().jwt(j -> j.claim("tenant_id", "bank-a")).authorities(
                new SimpleGrantedAuthority("SCOPE_svc:customer.write"),
                new SimpleGrantedAuthority("SCOPE_svc:customer.read"));
        String body = """
                {"partyId":"C-1001","channel":"PUSH","event":"COMPLETED","template":"PAYMENT_COMPLETED","message":"Paid S$200.00 to Rohan","amount":{"currency":"SGD","amountMinor":20000},"payeeNameMasked":"ROHAN **","reference":"pmt_1"}""";

        var first = mvc.perform(post("/api/v1/alerts").with(writer).header("Idempotency-Key", "alt-key-1")
                        .contentType(MediaType.APPLICATION_JSON).content(body))
                .andExpect(status().isCreated()).andExpect(openApi().isValid(SPEC))
                .andExpect(jsonPath("$.status").value("SENT"))
                .andExpect(jsonPath("$.providerNotificationId").value("NTF-000001"))
                .andReturn();
        String alertId = com.jayway.jsonpath.JsonPath.read(first.getResponse().getContentAsString(), "$.alertId");

        // Repeating with the same Idempotency-Key returns 200 replay and does not invoke NotificationPort again
        mvc.perform(post("/api/v1/alerts").with(writer).header("Idempotency-Key", "alt-key-1")
                        .contentType(MediaType.APPLICATION_JSON).content(body))
                .andExpect(status().isOk()).andExpect(openApi().isValid(SPEC))
                .andExpect(header().string("Idempotency-Replayed", "true"))
                .andExpect(jsonPath("$.alertId").value(alertId));

        assertThat(fakeNotify.sendCalls).isEqualTo(1);
        assertThat(jdbc.sql("SELECT count(*) FROM cus_alert WHERE tenant_id = 'bank-a'").query(Integer.class).single())
                .isEqualTo(1);
        assertThat(jdbc.sql("SELECT count(*) FROM cus_outbox WHERE event_type = 'customer.alert.sent.v1'").query(Integer.class).single())
                .isEqualTo(1);

        // Notify down answers 503 NOTIFY_UNAVAILABLE
        fakeNotify.down = true;
        mvc.perform(post("/api/v1/alerts").with(writer).header("Idempotency-Key", "alt-key-2")
                        .contentType(MediaType.APPLICATION_JSON).content(body))
                .andExpect(status().isServiceUnavailable()).andExpect(openApi().isValid(SPEC))
                .andExpect(jsonPath("$.code").value("NOTIFY_UNAVAILABLE"));
    }
}
