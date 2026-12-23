package com.horus.bap.payments.adapter.out.acl;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

import com.horus.bap.commons.money.Money;
import com.horus.bap.payments.application.port.out.CoreAccounts;
import com.horus.bap.payments.application.port.out.CoreLiens;
import com.horus.bap.payments.application.port.out.PaymentHub;
import com.horus.bap.payments.application.port.out.PaymentHub.Instruction;
import com.horus.bap.payments.application.port.out.PaymentHub.Refused;
import com.horus.bap.payments.application.port.out.PaymentHub.SubmitOutcome;
import com.horus.bap.payments.domain.model.AccountBalance;
import java.time.Instant;
import java.util.List;
import java.util.Optional;
import org.junit.jupiter.api.Test;

/**
 * Satish has S$3,949.80 on Everyday and S$3,000.00 of it is locked, so S$949.80 is free. The hub refuses a payment above S$949.80
 * with insufficient funds; when the balance would cover it, the customer must be told the money is locked, not to add funds.
 */
class LienAwarePaymentHubTest {

    static final String ACC = "100-200001-1";
    static final Instant AT = Instant.parse("2026-12-12T09:00:00Z");

    final PaymentHub hub = mock(PaymentHub.class);
    final CoreAccounts accounts = mock(CoreAccounts.class);
    final CoreLiens liens = mock(CoreLiens.class);
    final LienAwarePaymentHub wrapped = new LienAwarePaymentHub(hub, accounts, liens);

    private void state(long balanceMinor, long lockedMinor, String lienStatus) {
        when(accounts.balance("bank-a", ACC)).thenReturn(Optional.of(new AccountBalance(ACC, "C-1001", "EVERYDAY", "SGD",
                Money.ofMinor("SGD", balanceMinor), Money.ofMinor("SGD", balanceMinor - lockedMinor), AT)));
        when(liens.list("bank-a", ACC)).thenReturn(List.of(new CoreLiens.Lien("LIN-1", "lck_x", Money.ofMinor("SGD", lockedMinor), lienStatus)));
    }

    private SubmitOutcome submit(long amountMinor, String hubReason) {
        Instruction i = new Instruction("pmt_1", "E2E1", "7c9e6679-7425-40de-944b-e07fc1f90ae7", "INSTANT", Money.ofMinor("SGD", amountMinor),
                null, null, ACC, "Satish", "ACCOUNT", "0123456789", "DBSSSGSG", "Lim Mei Ling", null, "Demo", null);
        when(hub.submit(anyString(), any())).thenReturn(new Refused(hubReason, "refused", "AM04", null));
        return wrapped.submit("bank-a", i);
    }

    @Test
    void aPaymentThatNeedsLockedMoneyIsRefusedAsFundsLocked() {
        state(394_980, 300_000, "ACTIVE");
        assertThat(submit(120_000, "INSUFFICIENT_FUNDS")).isInstanceOfSatisfying(Refused.class, r -> {
            assertThat(r.reasonCode()).isEqualTo("FUNDS_LOCKED");
            assertThat(r.isoReasonCode()).isEqualTo("AM04");
        });
    }

    @Test
    void aPaymentAboveTheWholeBalanceStaysInsufficientFunds() {
        state(394_980, 300_000, "ACTIVE");
        assertThat(submit(500_000, "INSUFFICIENT_FUNDS")).isInstanceOfSatisfying(Refused.class,
                r -> assertThat(r.reasonCode()).isEqualTo("INSUFFICIENT_FUNDS"));
    }

    @Test
    void aReleasedLockDoesNotMakeItFundsLocked() {
        state(394_980, 300_000, "RELEASED");
        assertThat(submit(500_000, "INSUFFICIENT_FUNDS")).isInstanceOfSatisfying(Refused.class,
                r -> assertThat(r.reasonCode()).isEqualTo("INSUFFICIENT_FUNDS"));
    }

    @Test
    void otherRefusalsPassThroughUntouched() {
        state(394_980, 300_000, "ACTIVE");
        assertThat(submit(120_000, "ACCOUNT_BLOCKED")).isInstanceOfSatisfying(Refused.class,
                r -> assertThat(r.reasonCode()).isEqualTo("ACCOUNT_BLOCKED"));
    }

    @Test
    void whenTheCoreCannotBeReadTheRefusalStaysInsufficientFunds() {
        when(accounts.balance("bank-a", ACC)).thenThrow(new CoreAccounts.CoreUnavailable("down", null));
        assertThat(submit(120_000, "INSUFFICIENT_FUNDS")).isInstanceOfSatisfying(Refused.class,
                r -> assertThat(r.reasonCode()).isEqualTo("INSUFFICIENT_FUNDS"));
    }
}
