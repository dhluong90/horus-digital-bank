package com.horus.bap.payments.domain;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import com.horus.bap.commons.money.Money;
import com.horus.bap.payments.domain.model.OrderStatus;
import com.horus.bap.payments.domain.model.PaymentOrder;
import java.time.Instant;
import java.time.LocalDate;
import org.junit.jupiter.api.Test;

class PaymentOrderTest {

    private static PaymentOrder satishPaysRohan(String amount) {
        return PaymentOrder.create("bank-a", "pmt_1", "INTERNAL_TRANSFER", "C-1001", "acc_satish", "acc_rohan", Money.of("SGD", amount),
                "Dinner", null, "uetr-1", LocalDate.of(2026, 12, 1), Instant.EPOCH);
    }

    @Test
    void createdOrderCompletesOnceWithHoldAndJournal() {
        PaymentOrder done = satishPaysRohan("200.00").completed("hld_1", "jnl_1", Instant.EPOCH);
        assertThat(done.status()).isEqualTo(OrderStatus.COMPLETED);
        assertThat(done.journalId()).isEqualTo("jnl_1");
        assertThatThrownBy(() -> done.rejected("X", "y", Instant.EPOCH)).isInstanceOf(IllegalStateException.class);
    }

    @Test
    void rejectedOrderKeepsTheReason() {
        PaymentOrder rejected = satishPaysRohan("5000.01").rejected("LIMIT_EXCEEDED", "Daily limit exceeded", Instant.EPOCH);
        assertThat(rejected.reasonCode()).isEqualTo("LIMIT_EXCEEDED");
        assertThatThrownBy(() -> rejected.completed("h", "j", Instant.EPOCH)).isInstanceOf(IllegalStateException.class);
    }

    @Test
    void orderNeedsAPositiveAmountAndTwoDifferentAccounts() {
        assertThatThrownBy(() -> satishPaysRohan("0.00")).isInstanceOf(IllegalArgumentException.class);
        assertThatThrownBy(() -> PaymentOrder.create("bank-a", "p", "INTERNAL_TRANSFER", "C-1001", "a", "a", Money.of("SGD", "1.00"),
                null, null, "u", LocalDate.EPOCH, Instant.EPOCH)).isInstanceOf(IllegalArgumentException.class);
    }
}
