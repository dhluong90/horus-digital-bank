package com.horus.bap.payments.adapter.out.acl;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

import com.horus.bap.commons.money.Money;
import com.horus.bap.payments.application.port.out.CoreAccounts;
import com.horus.bap.payments.application.port.out.CoreHolds;
import com.horus.bap.payments.application.port.out.CoreHolds.Insufficient;
import com.horus.bap.payments.application.port.out.CoreLiens;
import com.horus.bap.payments.domain.model.AccountBalance;
import java.time.Instant;
import java.util.List;
import java.util.Optional;
import org.junit.jupiter.api.Test;

/** Satish has S$12,500.00; S$10,000.00 is locked; he pays S$5,000.00. The core says "insufficient" either way. */
class LienAwareCoreHoldsTest {

    static final String ACC = "100-200001-1";
    static final Money FIVE_K = Money.ofMinor("SGD", 500_000);
    static final Instant AT = Instant.parse("2026-12-12T09:00:00Z");

    final CoreHolds core = mock(CoreHolds.class);
    final CoreAccounts accounts = mock(CoreAccounts.class);
    final CoreLiens liens = mock(CoreLiens.class);
    final LienAwareCoreHolds holds = new LienAwareCoreHolds(core, accounts, liens);

    private void balance(long minor) {
        when(accounts.balance("bank-a", ACC)).thenReturn(Optional.of(new AccountBalance(ACC, "C-1001", "SAVINGS", "SGD",
                Money.ofMinor("SGD", minor), Money.ofMinor("SGD", 0), AT)));
    }

    private void lien(long minor, String status) {
        when(liens.list("bank-a", ACC)).thenReturn(List.of(new CoreLiens.Lien("LIN-1", "lck_x", Money.ofMinor("SGD", minor), status)));
    }

    private CoreHolds.PlaceOutcome place() {
        return holds.place("bank-a", "pay_1", ACC, FIVE_K, AT);
    }

    @Test
    void aBalanceThatCoversTheAmountButIsLockedAnswersFundsLocked() {
        when(core.place(anyString(), anyString(), anyString(), any(), any())).thenReturn(new Insufficient("INSUFFICIENT_FUNDS", "low"));
        balance(1_250_000);
        lien(1_000_000, "ACTIVE");
        assertThat(place()).isInstanceOfSatisfying(Insufficient.class, i -> assertThat(i.reasonCode()).isEqualTo("FUNDS_LOCKED"));
    }

    @Test
    void aBalanceThatDoesNotCoverTheAmountStaysInsufficientFundsLockOrNot() {
        when(core.place(anyString(), anyString(), anyString(), any(), any())).thenReturn(new Insufficient("INSUFFICIENT_FUNDS", "low"));
        balance(400_000);
        lien(100_000, "ACTIVE");
        assertThat(place()).isInstanceOfSatisfying(Insufficient.class, i -> assertThat(i.reasonCode()).isEqualTo("INSUFFICIENT_FUNDS"));
    }

    @Test
    void aReleasedLienDoesNotMakeItFundsLocked() {
        when(core.place(anyString(), anyString(), anyString(), any(), any())).thenReturn(new Insufficient("INSUFFICIENT_FUNDS", "low"));
        balance(1_250_000);
        lien(1_000_000, "RELEASED");
        assertThat(place()).isInstanceOfSatisfying(Insufficient.class, i -> assertThat(i.reasonCode()).isEqualTo("INSUFFICIENT_FUNDS"));
    }

    @Test
    void whenTheCoreCannotBeReadTheSafeAnswerIsInsufficientFunds() {
        when(core.place(anyString(), anyString(), anyString(), any(), any())).thenReturn(new Insufficient("INSUFFICIENT_FUNDS", "low"));
        when(accounts.balance("bank-a", ACC)).thenThrow(new CoreAccounts.CoreUnavailable("down", null));
        assertThat(place()).isInstanceOfSatisfying(Insufficient.class, i -> assertThat(i.reasonCode()).isEqualTo("INSUFFICIENT_FUNDS"));
    }

    @Test
    void aPlacedHoldIsPassedThroughWithoutReadingTheCore() {
        when(core.place(anyString(), anyString(), anyString(), any(), any())).thenReturn(new CoreHolds.Placed("hld_1"));
        assertThat(place()).isEqualTo(new CoreHolds.Placed("hld_1"));
        org.mockito.Mockito.verifyNoInteractions(accounts, liens);
    }
}
