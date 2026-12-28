package com.horus.bap.paymentprocess.adapter.out.process;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.RETURNS_DEEP_STUBS;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

import com.horus.bap.commons.money.Money;
import com.horus.bap.paymentprocess.domain.model.PaymentCase;
import com.horus.bap.paymentprocess.domain.model.ScheduleSpec;
import io.github.dhluong90.bpm.process.api.ProcessEngine;
import io.github.dhluong90.bpm.process.api.StartRequest;
import java.time.Instant;
import java.time.LocalDate;
import java.util.ArrayList;
import java.util.List;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.security.authentication.TestingAuthenticationToken;
import org.springframework.security.core.Authentication;
import org.springframework.security.core.context.SecurityContextHolder;
import org.springframework.security.oauth2.server.resource.authentication.JwtAuthenticationToken;

/** #732: whom the engine sees when a payment starts: the customer who is signed in, or the owner of the plan for that one call. */
class PlanStartIdentityTest {

    final List<Authentication> seen = new ArrayList<>();
    final ProcessEngine engine = mock(ProcessEngine.class, RETURNS_DEEP_STUBS);
    boolean engineDown;

    @BeforeEach
    void engineNotesWhoStarts() {
        SecurityContextHolder.clearContext();
        var started = engine.start(any(StartRequest.class));
        when(engine.start(any(StartRequest.class))).thenAnswer(call -> {
            seen.add(SecurityContextHolder.getContext().getAuthentication());
            if (engineDown) {
                throw new IllegalStateException("the engine is down");
            }
            return started;
        });
    }

    @AfterEach
    void clear() {
        SecurityContextHolder.clearContext();
    }

    private static PaymentCase rent() {
        return PaymentCase.open("bank-a", "pmt_01JD00000000000000000000A1", "C-1001", "SG_FAST_ACCOUNT", "100-200001-1", "0123456789",
                "DBSSSGSG", "Tan Mei Ling", Money.ofMinor("SGD", 50_000), "Rent", null, "u", Instant.EPOCH);
    }

    private static PaymentCase secondRentOfThePlan() {
        return rent().withAttrs(new ScheduleSpec(LocalDate.parse("2027-02-01"), null, null, null, null, null,
                "sti_01JD0000000000000000000001", 2).toAttrs());
    }

    @Test
    void aLaterPaymentStartsForTheTenantAndCustomerOfTheStoredCaseWithOneRightAndNothingStays() {
        new EngineProcessLauncher(engine).start(secondRentOfThePlan(), null, false);

        var who = (JwtAuthenticationToken) seen.getFirst();
        assertThat(who.getToken().getClaimAsString("tenant_id")).isEqualTo("bank-a");
        assertThat(who.getToken().getClaimAsString("customer_id")).isEqualTo("C-1001");
        assertThat(who.getAuthorities()).extracting(Object::toString).containsExactly("ROLE_PAYMENT_PLAN_START");
        assertThat(SecurityContextHolder.getContext().getAuthentication()).isNull();
    }

    @Test
    void nothingStaysAfterAnErrorEither() {
        engineDown = true;
        assertThatThrownBy(() -> new EngineProcessLauncher(engine).start(secondRentOfThePlan(), null, false)).isInstanceOf(IllegalStateException.class);
        assertThat(seen.getFirst()).isInstanceOf(JwtAuthenticationToken.class);
        assertThat(SecurityContextHolder.getContext().getAuthentication()).isNull();
    }

    @Test
    void aPaymentOutsideAPlanGetsNoIdentityFromTheService() {
        new EngineProcessLauncher(engine).start(rent(), null, false);
        assertThat(seen).containsExactly((Authentication) null);
    }

    @Test
    void whoeverIsSignedInStaysTheOneWhoStarts() {
        var customer = new TestingAuthenticationToken("C-1001", null, "ROLE_PAYMENT_CHANNEL");
        SecurityContextHolder.getContext().setAuthentication(customer);
        new EngineProcessLauncher(engine).start(secondRentOfThePlan(), null, false);
        assertThat(seen).containsExactly(customer);
    }
}
