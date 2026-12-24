package com.horus.bap.payments;

import static com.atlassian.oai.validator.mockmvc.OpenApiValidationMatchers.openApi;
import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;
import static org.springframework.security.test.web.servlet.request.SecurityMockMvcRequestPostProcessors.jwt;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import com.horus.bap.commons.money.Money;
import com.horus.bap.payments.application.port.out.CoreBillers;
import com.horus.bap.payments.application.port.out.PaymentHub;
import com.horus.bap.payments.application.port.out.PaymentHub.Acknowledged;
import com.horus.bap.payments.domain.model.v2.HubStatus;
import com.horus.bap.payments.domain.model.v2.HubUpdate;
import java.time.Instant;
import java.util.concurrent.atomic.AtomicBoolean;
import org.mockito.ArgumentCaptor;
import org.springframework.transaction.support.TransactionSynchronizationManager;
import com.horus.bap.payments.application.port.out.CoreHolds;
import com.horus.bap.payments.domain.model.Biller;
import com.horus.bap.payments.domain.model.BillerFigures;
import com.horus.bap.payments.domain.model.BillerStatus;
import com.horus.bap.payments.domain.model.SettlementMode;
import java.time.LocalDate;
import java.util.List;
import java.util.Optional;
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
import org.springframework.test.context.DynamicPropertyRegistry;
import org.springframework.test.context.DynamicPropertySource;
import org.springframework.test.context.bean.override.mockito.MockitoBean;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.ResultActions;
import org.springframework.test.web.servlet.request.RequestPostProcessor;
import org.testcontainers.postgresql.PostgreSQLContainer;

/**
 * Paying a biller, including the bank's own card and loan (#310): the reference format and the Luhn check digit, the card
 * figures that only the owner sees and only when the processor returns them (D-114), and an order that settles to the processor's
 * account without any request field choosing the destination.
 */
@SpringBootTest(properties = {"horus.events.relay-enabled=false", "spring.kafka.admin.fail-fast=false",
        "payments.billers.figures.max-reads=3", "payments.billers.processor-cache-ttl=PT0S"})
@AutoConfigureMockMvc
class BillerApiTest {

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
    static final String CARD = "5555555555554444";
    static final String BAD_CARD = "5555555555554445";

    @Autowired MockMvc mvc;
    @Autowired JdbcClient jdbc;
    @MockitoBean CoreBillers core;
    @MockitoBean PaymentHub hub;
    @MockitoBean CoreHolds holds;

    @BeforeEach
    void setUp() {
        jdbc.sql("TRUNCATE pay_order, pay_idempotency, pay_outbox, pay_proxy_lookup_budget").update();
        Biller ownCard = new Biller("bank-a", "OWN-CARD", "HORUS Card", SettlementMode.ONUS, "100-900001-0", "HORUSSGSG",
                "^[0-9]{16}$", BillerStatus.ACTIVE, "OWN_CARD", "LUHN");
        when(core.billers("bank-a")).thenReturn(List.of(ownCard));
        when(core.figures("bank-a", "OWN-CARD", CARD)).thenReturn(Optional.of(new BillerFigures("OWN-CARD", "OWN_CARD", "C-1001",
                Money.ofMinor("SGD", 40000), Money.ofMinor("SGD", 2500), null, LocalDate.parse("2026-12-28"))));
    }

    static RequestPostProcessor customer(String id) {
        return jwt().jwt(j -> j.claim("tenant_id", "bank-a")).authorities(
                new SimpleGrantedAuthority("SCOPE_svc:payments.write"), new SimpleGrantedAuthority("SCOPE_svc:payments.read"),
                new SimpleGrantedAuthority("SCOPE_svc:on-behalf"));
    }

    private ResultActions call(String path, String customerId, String key, String body) throws Exception {
        return mvc.perform(post(path).with(customer(customerId)).header("X-Customer-Id", customerId)
                .header("Idempotency-Key", key).contentType(MediaType.APPLICATION_JSON).content(body));
    }

    private static String ref(String reference) {
        return "{\"reference\":\"" + reference + "\"}";
    }

    /**
     * #622: a biller settled at this bank is paid book to book, so the core must hold its settlement account or the hub refuses the
     * bill. Compares the billers the migrations leave in the table with the seeded accounts of the simulated core; reads that file as
     * data, like the realm file in ServiceOnlyScopeTest.
     */
    @Test
    void everyBillerSettledAtThisBankNamesAnAccountTheSimulatedCoreHolds() {
        var yaml = new org.springframework.beans.factory.config.YamlPropertiesFactoryBean();
        yaml.setResources(new org.springframework.core.io.FileSystemResource("../../adapters/core-acl/src/main/resources/application.yml"));
        var core = yaml.getObject();
        List<String> sgdAccounts = java.util.stream.IntStream.iterate(0,
                        i -> core.containsKey("acl.core.simulated.accounts[" + i + "].id"), i -> i + 1)
                .mapToObj(i -> "acl.core.simulated.accounts[" + i + "].")
                .filter(a -> "SGD".equals(core.getProperty(a + "currency"))).map(a -> core.getProperty(a + "id")).toList();
        List<String> onUs = jdbc.sql("SELECT settlement_account_id FROM pay_biller WHERE settlement_mode = 'ONUS' ORDER BY biller_code")
                .query(String.class).list();

        assertThat(onUs).as("billers settled at this bank").isNotEmpty();
        assertThat(sgdAccounts).as("accounts of the simulated core").containsAll(onUs);
    }

    @Test
    void aReferenceThatFitsTheBillersFormatIsAccepted() throws Exception {
        call("/api/v1/billers/SP-SERVICES:check-reference", "C-1001", "k1", ref("8812345678"))
                .andExpect(status().isNoContent()).andExpect(openApi().isValid(SPEC));
    }

    @Test
    void aWrongFormatOrAFailedCheckDigitGetsTheSameNeutralRefusal() throws Exception {
        String short1 = call("/api/v1/billers/SP-SERVICES:check-reference", "C-1001", "k1", ref("123"))
                .andExpect(status().isUnprocessableEntity()).andExpect(openApi().isValid(SPEC))
                .andExpect(jsonPath("$.code").value("BILLER_REFERENCE_INVALID")).andReturn().getResponse().getContentAsString();
        String luhn = call("/api/v1/billers/OWN-CARD:check-reference", "C-1001", "k2", ref(BAD_CARD))
                .andExpect(status().isUnprocessableEntity()).andExpect(jsonPath("$.code").value("BILLER_REFERENCE_INVALID"))
                .andReturn().getResponse().getContentAsString();
        assertThat(luhn).doesNotContain(BAD_CARD);
        assertThat(short1).doesNotContain("123\"");
        call("/api/v1/billers/OWN-CARD:check-reference", "C-1001", "k3", ref(CARD)).andExpect(status().isNoContent());
    }

    @Test
    void theOwnerSeesTheFiguresTheProcessorReturnedAndNobodyElseSeesAnything() throws Exception {
        call("/api/v1/billers/OWN-CARD:read-figures", "C-1001", "f1", ref(CARD))
                .andExpect(status().isOk()).andExpect(openApi().isValid(SPEC))
                .andExpect(jsonPath("$.statementBalance.amountMinor").value(40000))
                .andExpect(jsonPath("$.minimumDue.amountMinor").value(2500))
                .andExpect(jsonPath("$.dueDate").value("2026-12-28"))
                .andExpect(jsonPath("$.instalment").doesNotExist());
        call("/api/v1/billers/OWN-CARD:read-figures", "C-2002", "f2", ref(CARD)).andExpect(status().isNoContent());
        call("/api/v1/billers/OWN-CARD:read-figures", "C-1001", "f3", ref("4111111111111111")).andExpect(status().isNoContent());
    }

    @Test
    void figureReadsAreRateLimitedPerCustomer() throws Exception {
        for (int i = 0; i < 3; i++) {
            call("/api/v1/billers/OWN-CARD:read-figures", "C-2002", "g" + i, ref(CARD)).andExpect(status().isNoContent());
        }
        call("/api/v1/billers/OWN-CARD:read-figures", "C-2002", "g9", ref(CARD)).andExpect(status().isTooManyRequests())
                .andExpect(jsonPath("$.code").value("BILLER_LOOKUPS_LIMITED"));
    }

    @Test
    void aBillOrderToTheOwnCardSettlesToTheProcessorAccountAndTheResponseHidesIt() throws Exception {
        String body = """
                {"paymentId":"pmt_01JD00000000000000000000B1","paymentType":"SG_BILL","partyId":"C-1001",
                 "debtorAccount":{"accountId":"acc_01JD00000000000000000000A1","name":"Tan Wei Ming"},
                 "amount":{"currency":"SGD","amountMinor":2500},
                 "creditor":{"kind":"BILLER","billerCode":"OWN-CARD","billReference":"%s"},
                 "uetr":"7c9e6679-7425-40de-944b-e07fc1f90ae7","endToEndId":"E2E01JD00000000000000000000B1"}"""
                .formatted(CARD);
        String created = mvc.perform(post("/api/v2/payment-orders").with(customer("C-1001")).header("X-Customer-Id", "C-1001").header("Idempotency-Key", "o1")
                        .contentType(MediaType.APPLICATION_JSON).content(body))
                .andExpect(status().isCreated()).andExpect(openApi().isValid(SPEC))
                .andExpect(jsonPath("$.creditor.billerCode").value("OWN-CARD")).andReturn().getResponse().getContentAsString();
        assertThat(created).doesNotContain("100-900001-0", CARD).contains("************4444");
        String stored = jdbc.sql("SELECT creditor::text FROM pay_order").query(String.class).single();
        assertThat(stored).contains("100-900001-0");

        String bad = body.replace("pmt_01JD00000000000000000000B1", "pmt_01JD00000000000000000000B2").replace(CARD, BAD_CARD);
        mvc.perform(post("/api/v2/payment-orders").with(customer("C-1001")).header("X-Customer-Id", "C-1001").header("Idempotency-Key", "o2")
                        .contentType(MediaType.APPLICATION_JSON).content(bad))
                .andExpect(status().isUnprocessableEntity()).andExpect(jsonPath("$.code").value("BILLER_REFERENCE_INVALID"));
        assertThat(jdbc.sql("SELECT count(*) FROM pay_order").query(Long.class).single()).isEqualTo(1L);
    }

    private static String billOrder(String paymentId, String code, String reference) {
        return """
                {"paymentId":"%s","paymentType":"SG_BILL","partyId":"C-1001",
                 "debtorAccount":{"accountId":"acc_01JD00000000000000000000A1","name":"Tan Wei Ming"},
                 "amount":{"currency":"SGD","amountMinor":2500},
                 "creditor":{"kind":"BILLER","billerCode":"%s","billReference":"%s"},
                 "uetr":"7c9e6679-7425-40de-944b-e07fc1f90ae7","endToEndId":"E2E%s"}"""
                .formatted(paymentId, code, reference, paymentId.substring(4));
    }

    private void createBill(String paymentId, String code, String reference, String key) throws Exception {
        mvc.perform(post("/api/v2/payment-orders").with(customer("C-1001")).header("X-Customer-Id", "C-1001").header("Idempotency-Key", key)
                .contentType(MediaType.APPLICATION_JSON).content(billOrder(paymentId, code, reference))).andExpect(status().isCreated());
    }

    private void toRouted(String paymentId) throws Exception {
        String base = "/api/v2/payment-orders/" + paymentId;
        mvc.perform(post(base + ":validate").with(customer("C-1001")).header("Idempotency-Key", "v-" + paymentId)
                .contentType(MediaType.APPLICATION_JSON).content("{\"creditorDisplayName\":\"HORUS C***\"}")).andExpect(status().isOk());
        mvc.perform(post(base + ":authorise").with(customer("C-1001")).header("Idempotency-Key", "a-" + paymentId)
                .contentType(MediaType.APPLICATION_JSON).content("{\"limitReservationId\":\"lim_01JD00000000000000000000X1\"}")).andExpect(status().isOk());
        when(hub.submit(eq("bank-a"), any())).thenReturn(new Acknowledged(new HubUpdate(HubStatus.ACCP, "HUB-1", null, null, Instant.now(), 1L, null)));
        mvc.perform(post(base + ":submit-to-hub").with(customer("C-1001")).header("Idempotency-Key", "s-" + paymentId)).andExpect(status().isOk());
    }

    /** An's review of #510: a card number must not be readable from the table, a backup or the hub instruction. */
    @Test
    void aCardNumberIsNeverStoredInClearAndTheHubGetsOnlyTheMaskedCardNumber() throws Exception {
        String id = "pmt_01JD00000000000000000000B3";
        createBill(id, "OWN-CARD", CARD, "p1");

        String creditor = jdbc.sql("SELECT creditor::text FROM pay_order WHERE payment_id = ?").param(id).query(String.class).single();
        String key = jdbc.sql("SELECT creditor_account_id FROM pay_order WHERE payment_id = ?").param(id).query(String.class).single();
        String everything = jdbc.sql("SELECT t::text FROM pay_order t WHERE payment_id = ?").param(id).query(String.class).single();
        String idempotency = jdbc.sql("SELECT coalesce(string_agg(t::text, ' '), '') FROM pay_idempotency t").query(String.class).single();
        assertThat(everything).doesNotContain(CARD);
        assertThat(idempotency).doesNotContain(CARD);
        assertThat(creditor).contains("billReferenceEnc", "************4444");
        assertThat(key).startsWith("BILLER:").doesNotContain(CARD);

        toRouted(id);
        ArgumentCaptor<PaymentHub.Instruction> sent = ArgumentCaptor.forClass(PaymentHub.Instruction.class);
        verify(hub).submit(eq("bank-a"), sent.capture());
        assertThat(sent.getValue().remittance()).isEqualTo("REF ************4444");
    }

    @Test
    void aUtilityBillCarriesItsOwnReferenceToTheHubWhichIsNotACardNumber() throws Exception {
        String id = "pmt_01JD00000000000000000000B4";
        createBill(id, "SP-SERVICES", "8812345678", "p2");
        assertThat(jdbc.sql("SELECT creditor::text FROM pay_order WHERE payment_id = ?").param(id).query(String.class).single())
                .doesNotContain("8812345678");
        toRouted(id);
        ArgumentCaptor<PaymentHub.Instruction> sent = ArgumentCaptor.forClass(PaymentHub.Instruction.class);
        verify(hub).submit(eq("bank-a"), sent.capture());
        assertThat(sent.getValue().remittance()).isEqualTo("REF 8812345678");
    }

    @Test
    void theSealedCopyIsDeletedWhenTheOrderEnds() throws Exception {
        String id = "pmt_01JD00000000000000000000B5";
        createBill(id, "OWN-CARD", CARD, "p3");
        mvc.perform(post("/api/v2/payment-orders/" + id + ":validate").with(customer("C-1001")).header("Idempotency-Key", "v5")
                .contentType(MediaType.APPLICATION_JSON).content("{\"creditorDisplayName\":\"HORUS C***\"}")).andExpect(status().isOk());
        mvc.perform(post("/api/v2/payment-orders/" + id + ":reject").with(customer("C-1001")).header("Idempotency-Key", "r5")
                .contentType(MediaType.APPLICATION_JSON).content("{\"reasonCode\":\"CUSTOMER_REQUEST\",\"reasonMessage\":\"stopped\"}"));
        String status = jdbc.sql("SELECT status FROM pay_order WHERE payment_id = ?").param(id).query(String.class).single();
        if ("REJECTED".equals(status)) {
            String creditor = jdbc.sql("SELECT creditor::text FROM pay_order WHERE payment_id = ?").param(id).query(String.class).single();
            assertThat(creditor).doesNotContain("billReferenceEnc", CARD).contains("************4444");
        }
        assertThat(status).isEqualTo("REJECTED");
    }

    /** Kiến's review of #510: the processor directory is read before the idempotent transaction opens, never inside it. */
    @Test
    void theProcessorIsAskedBeforeTheTransactionOpens() throws Exception {
        AtomicBoolean inTransaction = new AtomicBoolean(false);
        Biller ownCard = new Biller("bank-a", "OWN-CARD", "HORUS Card", SettlementMode.ONUS, "100-900001-0", "HORUSSGSG",
                "^[0-9]{16}$", BillerStatus.ACTIVE, "OWN_CARD", "LUHN");
        when(core.billers("bank-a")).thenAnswer(inv -> {
            if (TransactionSynchronizationManager.isActualTransactionActive()) {
                inTransaction.set(true);
            }
            return List.of(ownCard);
        });
        createBill("pmt_01JD00000000000000000000B6", "OWN-CARD", CARD, "p6");
        verify(core, org.mockito.Mockito.atLeastOnce()).billers("bank-a");
        assertThat(inTransaction).isFalse();
    }
}
