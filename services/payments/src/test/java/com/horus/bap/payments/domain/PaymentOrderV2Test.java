package com.horus.bap.payments.domain;

import static org.assertj.core.api.Assertions.assertThat;

import com.horus.bap.commons.money.Money;
import com.horus.bap.payments.domain.model.v2.HubStatus;
import com.horus.bap.payments.domain.model.v2.HubUpdate;
import com.horus.bap.payments.domain.model.v2.OrderStateV2;
import com.horus.bap.payments.domain.model.v2.PaymentOrderV2;
import com.horus.bap.payments.domain.model.v2.PaymentOrderV2.Change;
import java.time.Duration;
import java.time.Instant;
import java.time.LocalDate;
import java.util.Map;
import org.junit.jupiter.api.Test;

/**
 * The hub status ranking of ADR-0008 and the "not found" rule of D-083, on the order alone. Tan Wei Ming sends SGD 250.00 to
 * his own current account (OWN_TRANSFER, INSTANT at the hub, receipt deadline 30 s after submission).
 */
class PaymentOrderV2Test {

    static final Instant T0 = Instant.parse("2026-12-09T02:00:00Z");
    static final Duration VALID_FOR = Duration.ofSeconds(30);
    static final Duration GRACE = Duration.ofSeconds(60);

    /** An AUTHORISED order whose single submission has been claimed. */
    static PaymentOrderV2 submitted() {
        PaymentOrderV2 o = PaymentOrderV2.create("bank-a", "pmt_01JD00000000000000000000R1", "OWN_TRANSFER", "C-1001", null,
                "acc_01JD00000000000000000000A1", Money.ofMinor("SGD", 25_000),
                Map.of("kind", "ACCOUNT", "accountNumber", "0123456789"), "Savings to current", null,
                "7c9e6679-7425-40de-944b-e07fc1f90ae7", "E2E01JD00000000000000000000R1", null, LocalDate.of(2026, 12, 9), T0);
        o = o.validated("T** W** M***", T0).order();
        o = o.authorised("lim_01JD00000000000000000000R1", null, T0).order();
        return o.submitting("s1", "INSTANT", T0.plus(VALID_FOR), T0);
    }

    static HubUpdate hub(HubStatus s, long sequence) {
        return new HubUpdate(s, "HUB-77", s == HubStatus.RJCT ? "HUB_REJECTED" : null, s == HubStatus.RJCT ? "AC04" : null,
                T0.plusSeconds(sequence), sequence, null);
    }

    static PaymentOrderV2 apply(PaymentOrderV2 o, HubStatus s, long sequence) {
        return o.applyHub(hub(s, sequence), T0.plusSeconds(sequence)).order();
    }

    @Test
    void accpAfterAcspIsIgnored() {
        PaymentOrderV2 sent = apply(apply(submitted(), HubStatus.ACCP, 1), HubStatus.ACSP, 2);

        Change late = sent.applyHub(hub(HubStatus.ACCP, 3), T0.plusSeconds(3));

        assertThat(sent.status()).isEqualTo(OrderStateV2.SENT);
        assertThat(late.changed()).isFalse();
        assertThat(late.order().status()).isEqualTo(OrderStateV2.SENT);
        assertThat(late.order().submission().hubStatus()).isEqualTo(HubStatus.ACSP);
    }

    @Test
    void pdngThenAccpWithAHigherSequenceResumes() {
        Change pending = submitted().applyHub(hub(HubStatus.PDNG, 1), T0.plusSeconds(1));
        assertThat(pending.order().status()).isEqualTo(OrderStateV2.ROUTED);
        assertThat(pending.order().hubPending()).isTrue();
        assertThat(pending.events()).containsExactly("payments.order.routed.v2", "payments.order.hub-pending.v2");

        Change resumed = pending.order().applyHub(hub(HubStatus.ACCP, 2), T0.plusSeconds(2));

        assertThat(resumed.order().status()).isEqualTo(OrderStateV2.ROUTED);
        assertThat(resumed.order().hubPending()).isFalse();
        assertThat(resumed.events()).containsExactly("payments.order.hub-resumed.v2");
    }

    @Test
    void stalePdngWithALowerSequenceIsIgnored() {
        PaymentOrderV2 accepted = apply(submitted(), HubStatus.ACCP, 2);

        Change stale = accepted.applyHub(hub(HubStatus.PDNG, 1), T0.plusSeconds(3));

        assertThat(stale.changed()).isFalse();
        assertThat(stale.order().hubPending()).isFalse();
        assertThat(stale.order().submission().hubSequence()).isEqualTo(2L);
    }

    @Test
    void rjctAfterAcscIsIgnored() {
        PaymentOrderV2 settled = apply(submitted(), HubStatus.ACSC, 3);

        Change late = settled.applyHub(hub(HubStatus.RJCT, 4), T0.plusSeconds(4));

        assertThat(settled.status()).isEqualTo(OrderStateV2.SETTLED);
        assertThat(late.changed()).isFalse();
        assertThat(late.order().status()).isEqualTo(OrderStateV2.SETTLED);
    }

    @Test
    void returnedBeforeSettledIsIgnoredAndAppliesAfter() {
        PaymentOrderV2 routed = apply(submitted(), HubStatus.ACCP, 1);

        Change early = routed.applyHub(hub(HubStatus.RETURNED, 2), T0.plusSeconds(2));
        assertThat(early.changed()).isFalse();
        assertThat(early.order().status()).isEqualTo(OrderStateV2.ROUTED);

        Change returned = apply(routed, HubStatus.ACSC, 3).applyHub(hub(HubStatus.RETURNED, 4), T0.plusSeconds(4));
        assertThat(returned.order().status()).isEqualTo(OrderStateV2.RETURNED);
        assertThat(returned.events()).containsExactly("payments.order.returned.v2");
    }

    @Test
    void notFoundUnseenIsNotFinalBeforeValidUntilPlusGrace() {
        Instant justBefore = T0.plus(VALID_FOR).plus(GRACE).minusSeconds(1);

        Change c = submitted().notFound(false, false, GRACE, justBefore);

        assertThat(c.changed()).isFalse();
        assertThat(c.order().status()).isEqualTo(OrderStateV2.AUTHORISED);
    }

    @Test
    void notFoundUnseenIsFinalAfterValidUntilPlusGrace() {
        Instant after = T0.plus(VALID_FOR).plus(GRACE);

        Change c = submitted().notFound(false, false, GRACE, after);

        assertThat(c.order().status()).isEqualTo(OrderStateV2.FAILED);
        assertThat(c.order().reasonCode()).isEqualTo(PaymentOrderV2.NOT_RECEIVED_BY_HUB);
        assertThat(c.events()).containsExactly("payments.order.failed.v2");
    }

    @Test
    void notFoundSeenByTheAclIsNotFinalEvenAfterTheDeadline() {
        Change c = submitted().notFound(false, true, GRACE, T0.plus(Duration.ofHours(1)));

        assertThat(c.changed()).isFalse();
    }

    @Test
    void notFoundDeclaredFinalByTheAclFailsAtOnce() {
        Change c = submitted().notFound(true, true, GRACE, T0.plusSeconds(1));

        assertThat(c.order().status()).isEqualTo(OrderStateV2.FAILED);
    }
}
