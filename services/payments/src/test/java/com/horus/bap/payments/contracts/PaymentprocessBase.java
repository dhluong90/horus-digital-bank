package com.horus.bap.payments.contracts;

import static org.springframework.security.test.web.servlet.request.SecurityMockMvcRequestPostProcessors.jwt;

import com.horus.bap.commons.money.Money;
import com.horus.bap.payments.application.port.out.StandingInstructionStore;
import com.horus.bap.payments.domain.model.v2.BusinessCalendar;
import com.horus.bap.payments.domain.model.v2.Recurrence;
import com.horus.bap.payments.domain.model.v2.StandingInstruction;
import java.time.Instant;
import java.time.LocalDate;
import java.util.Map;
import org.junit.jupiter.api.BeforeEach;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.security.core.authority.SimpleGrantedAuthority;
import org.springframework.test.web.servlet.request.RequestPostProcessor;

/**
 * Base of the payment-process contracts. The calls carry the token payment-process-svc holds: the narrow trace-write scope plus
 * svc:on-behalf, as in OpsApiTest (#332).
 */
public abstract class PaymentprocessBase extends ContractBase {

    static final String PLAN = "sti_01JD0000000000000000000CP1";

    @Autowired StandingInstructionStore plans;
    @Autowired BusinessCalendar calendar;

    /** Satish's S$500.00 rent on the first of each month (#732): the second payment, of 1 July 2026, was announced and has no order yet. */
    @BeforeEach
    void givenAPlanWhoseSecondPaymentWasAnnounced() {
        jdbc.sql("DELETE FROM pay_standing_instruction_order WHERE instruction_id = ?").params(PLAN).update();
        if (plans.find("bank-a", PLAN).isPresent()) {
            return;
        }
        Instant then = Instant.parse("2026-07-01T00:00:00Z");
        StandingInstruction plan = StandingInstruction.start("bank-a", PLAN, "C-1001", "SG_FAST_ACCOUNT", "100-200001-1",
                Money.ofMinor("SGD", 50_000), Map.of("kind", "ACCOUNT", "accountNumber", "0123456789", "bankCode", "DBSSSGSG", "name",
                        "Tan Mei Ling"), "Rent", null,
                new Recurrence(Recurrence.Frequency.MONTHLY, 1, null, null, BusinessCalendar.Rule.FOLLOWING), LocalDate.parse("2026-06-01"),
                calendar, then);
        plans.insert(plan, "customer:C-1001");
        plans.update(plan.afterOccurrence(calendar, then), "OCCURRENCE_DUE", "system:standing-instructions", "occurrence 2", then);
    }

    @Override
    protected RequestPostProcessor callerToken() {
        return jwt().jwt(j -> j.claim("tenant_id", "bank-a")).authorities(new SimpleGrantedAuthority("SCOPE_svc:payments.trace-write"),
                new SimpleGrantedAuthority("SCOPE_svc:payments.write"), new SimpleGrantedAuthority("SCOPE_svc:payments.read"),
                new SimpleGrantedAuthority("SCOPE_svc:on-behalf"));
    }
}
