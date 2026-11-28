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

    @Test
    void enforcesFullThirteenStatusTransitionMatrixAndRefusesDisallowedMoves() {
        PaymentOrder base = satishPaysRohan("100.00");
        Instant t1 = Instant.parse("2026-11-28T10:00:00Z");

        var expectedAllowed = java.util.Map.<OrderStatus, java.util.Set<OrderStatus>>ofEntries(
                java.util.Map.entry(OrderStatus.CREATED, java.util.EnumSet.of(
                        OrderStatus.INITIATED, OrderStatus.RESERVED, OrderStatus.COMPLETED, OrderStatus.REJECTED)),
                java.util.Map.entry(OrderStatus.INITIATED, java.util.EnumSet.of(
                        OrderStatus.REJECTED, OrderStatus.PENDING_REVIEW, OrderStatus.PENDING_AUTH,
                        OrderStatus.RESERVED, OrderStatus.SCHEDULED)),
                java.util.Map.entry(OrderStatus.SCHEDULED, java.util.EnumSet.of(
                        OrderStatus.INITIATED, OrderStatus.REJECTED)),
                java.util.Map.entry(OrderStatus.PENDING_REVIEW, java.util.EnumSet.of(
                        OrderStatus.INITIATED, OrderStatus.BLOCKED)),
                java.util.Map.entry(OrderStatus.PENDING_AUTH, java.util.EnumSet.of(
                        OrderStatus.EXPIRED, OrderStatus.RESERVED, OrderStatus.REJECTED)),
                java.util.Map.entry(OrderStatus.RESERVED, java.util.EnumSet.of(
                        OrderStatus.SENT, OrderStatus.COMPLETED, OrderStatus.REJECTED)),
                java.util.Map.entry(OrderStatus.SENT, java.util.EnumSet.of(
                        OrderStatus.FAILED, OrderStatus.UNKNOWN, OrderStatus.COMPLETED)),
                java.util.Map.entry(OrderStatus.UNKNOWN, java.util.EnumSet.of(
                        OrderStatus.FAILED, OrderStatus.COMPLETED)),
                java.util.Map.entry(OrderStatus.COMPLETED, java.util.EnumSet.of(OrderStatus.RETURNED)),
                java.util.Map.entry(OrderStatus.REJECTED, java.util.EnumSet.noneOf(OrderStatus.class)),
                java.util.Map.entry(OrderStatus.EXPIRED, java.util.EnumSet.noneOf(OrderStatus.class)),
                java.util.Map.entry(OrderStatus.BLOCKED, java.util.EnumSet.noneOf(OrderStatus.class)),
                java.util.Map.entry(OrderStatus.FAILED, java.util.EnumSet.noneOf(OrderStatus.class)),
                java.util.Map.entry(OrderStatus.RETURNED, java.util.EnumSet.noneOf(OrderStatus.class)));

        assertThat(java.util.Arrays.stream(OrderStatus.values())
                .filter(s -> s != OrderStatus.CREATED).count()).isEqualTo(13);

        for (OrderStatus from : OrderStatus.values()) {
            PaymentOrder atFrom = new PaymentOrder(base.tenantId(), base.paymentId(), base.paymentType(), base.partyId(),
                    base.debtorAccountId(), base.creditorAccountId(), base.amount(), base.remittanceInformation(),
                    base.endToEndId(), base.uetr(), from, base.businessDate(), null, null, null, null,
                    base.createdAt(), null);
            java.util.Set<OrderStatus> allowed = expectedAllowed.get(from);
            assertThat(from.allowedNext()).containsExactlyInAnyOrderElementsOf(allowed);
            for (OrderStatus to : OrderStatus.values()) {
                if (allowed.contains(to)) {
                    PaymentOrder moved = atFrom.transitionTo(to, "hld_x", "jnl_x", "CODE", "Msg", t1);
                    assertThat(moved.status()).isEqualTo(to);
                } else {
                    assertThatThrownBy(() -> atFrom.transitionTo(to, "hld_x", "jnl_x", "CODE", "Msg", t1))
                            .isInstanceOf(IllegalStateException.class)
                            .hasMessageContaining("cannot move from " + from + " to " + to);
                }
            }
        }
    }
}
