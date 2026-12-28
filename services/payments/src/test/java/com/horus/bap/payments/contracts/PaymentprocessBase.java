package com.horus.bap.payments.contracts;

import static org.springframework.security.test.web.servlet.request.SecurityMockMvcRequestPostProcessors.jwt;
import static org.springframework.security.test.web.servlet.setup.SecurityMockMvcConfigurers.springSecurity;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import com.horus.bap.commons.money.Money;
import com.horus.bap.payments.application.port.out.StandingInstructionStore;
import com.horus.bap.payments.application.service.Scheduling;
import com.horus.bap.payments.domain.model.v2.BusinessCalendar;
import com.horus.bap.payments.domain.model.v2.Recurrence;
import com.horus.bap.payments.domain.model.v2.StandingInstruction;
import java.time.Instant;
import java.time.LocalDate;
import java.util.Map;
import org.junit.jupiter.api.BeforeEach;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.beans.factory.annotation.Qualifier;
import org.springframework.boot.test.context.TestConfiguration;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Import;
import org.springframework.context.annotation.Primary;
import org.springframework.http.MediaType;
import org.springframework.security.core.authority.SimpleGrantedAuthority;
import org.springframework.test.web.servlet.request.RequestPostProcessor;
import org.springframework.test.web.servlet.setup.MockMvcBuilders;

/**
 * Base of the payment-process contracts. The calls carry the token payment-process-svc holds: the narrow trace-write scope plus
 * svc:on-behalf, as in OpsApiTest (#332).
 */
@Import(PaymentprocessBase.TheContractDateStaysPayable.class)
public abstract class PaymentprocessBase extends ContractBase {

    /** The contract names the fixed day 1 July 2026; the catch-up days must not run out on it. */
    @TestConfiguration
    static class TheContractDateStaysPayable {
        @Bean
        @Primary
        Scheduling wideScheduling(@Qualifier("scheduling") Scheduling s) {
            return new Scheduling(s.modes(), s.calendar(), s.maxDaysAhead(), 36_500, s.instructions(), s.instructionIds());
        }
    }

    static final String PLAN = "sti_01JD0000000000000000000CP1";
    private static final String FIRST = "pmt_01JD0000000000000000000CP1";

    @Autowired StandingInstructionStore plans;
    @Autowired BusinessCalendar calendar;

    /** Satish's S$500.00 rent on the first of each month (#732): the second payment, of 1 July 2026, was announced and has no order yet. */
    @BeforeEach
    void givenAPlanWhoseSecondPaymentWasAnnounced() throws Exception {
        jdbc.sql("DELETE FROM pay_standing_instruction_order WHERE instruction_id = ?").params(PLAN).update();
        if (plans.find("bank-a", PLAN).isEmpty()) {
            announceTheSecondPayment();
        }
        givenTheFirstPaymentWasSentInJune();
    }

    private void announceTheSecondPayment() {
        Instant then = Instant.parse("2026-07-01T00:00:00Z");
        StandingInstruction plan = StandingInstruction.start("bank-a", PLAN, "C-1001", "SG_FAST_ACCOUNT", "100-200001-1",
                Money.ofMinor("SGD", 50_000), Map.of("kind", "ACCOUNT", "accountNumber", "0123456789", "bankCode", "DBSSSGSG", "name",
                        "Tan Mei Ling"), "Rent", null,
                new Recurrence(Recurrence.Frequency.MONTHLY, 1, null, null, BusinessCalendar.Rule.FOLLOWING), LocalDate.parse("2026-06-01"),
                calendar, then);
        plans.insert(plan, "customer:C-1001");
        plans.update(plan.afterOccurrence(calendar, then), "OCCURRENCE_DUE", "system:standing-instructions", "occurrence 2", then);
    }

    /** Every plan starts with a payment the customer confirmed; the approval of the later ones is read from it (D-122). */
    private void givenTheFirstPaymentWasSentInJune() throws Exception {
        MockMvcBuilders.webAppContextSetup(context).apply(springSecurity()).build().perform(post("/api/v2/payment-orders").with(callerToken())
                .header("Idempotency-Key", "c-" + FIRST).contentType(MediaType.APPLICATION_JSON).content("""
                        {"paymentId":"%s","paymentType":"SG_FAST_ACCOUNT","partyId":"C-1001","debtorAccount":{"accountId":"100-200001-1"},
                         "amount":{"currency":"SGD","amountMinor":50000},
                         "creditor":{"kind":"ACCOUNT","accountNumber":"0123456789","bankCode":"DBSSSGSG","name":"Tan Mei Ling"},
                         "remittance":{"unstructured":"Rent"},"uetr":"7c9e6679-7425-40de-944b-e07fc1f90ae9","endToEndId":"E2EPLANFIRST"}"""
                        .formatted(FIRST))).andExpect(status().isCreated());
        jdbc.sql("UPDATE pay_order SET status = 'SETTLED', business_date = '2026-06-01', created_at = '2026-06-01T01:00:00Z', "
                + "authorisation_ref = 'chl-plan', auth_method = 'PASSKEY', signed_at = '2026-06-01T01:00:00Z', authorised_at = '2026-06-01T01:00:00Z' "
                + "WHERE payment_id = ?").params(FIRST).update();
        jdbc.sql("INSERT INTO pay_standing_instruction_order (tenant_id, instruction_id, occurrence, payment_id, linked_at) "
                + "VALUES ('bank-a', ?, 1, ?, '2026-06-01T01:00:00Z')").params(PLAN, FIRST).update();
    }

    @Override
    protected RequestPostProcessor callerToken() {
        return jwt().jwt(j -> j.claim("tenant_id", "bank-a")).authorities(new SimpleGrantedAuthority("SCOPE_svc:payments.trace-write"),
                new SimpleGrantedAuthority("SCOPE_svc:payments.write"), new SimpleGrantedAuthority("SCOPE_svc:payments.read"),
                new SimpleGrantedAuthority("SCOPE_svc:on-behalf"));
    }
}
