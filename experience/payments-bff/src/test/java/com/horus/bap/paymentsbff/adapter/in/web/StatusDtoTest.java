package com.horus.bap.paymentsbff.adapter.in.web;

import static org.assertj.core.api.Assertions.assertThat;

import com.horus.bap.commons.money.Money;
import com.horus.bap.paymentsbff.domain.model.PaymentStatus;
import java.time.Instant;
import org.junit.jupiter.api.Test;

class StatusDtoTest {

    private static Dtos.Status of(String code, String upstreamText) {
        return Dtos.Status.of(new PaymentStatus("pmt_1", PaymentStatus.State.REJECTED, "SG_FAST_ACCOUNT", "a", "b",
                Money.ofMinor("SGD", 1000), null, code, upstreamText, null, Instant.now(), null));
    }

    @Test
    void aFraudRefusalReachesTheCustomerAsPaymentDeclinedWithGenericText() {
        Dtos.Status s = of("FRAUD_SUSPECTED", "Fraud rule 7 hit");
        assertThat(s.reasonCode()).isEqualTo("PAYMENT_DECLINED");
        assertThat(s.reasonMessage()).doesNotContain("FRAUD", "Fraud");
    }

    @Test
    void aLimitRefusalKeepsItsCodeAndFixedWording() {
        Dtos.Status s = of("LIMIT_EXCEEDED", "Over the limit.");
        assertThat(s.reasonCode()).isEqualTo("LIMIT_EXCEEDED");
        assertThat(s.reasonMessage()).startsWith("This payment is over your limit.");
    }

    @Test
    void aFundsLockedRejectionKeepsItsCodeAndFixedWording() {
        Dtos.Status s = of("FUNDS_LOCKED", "lien LIN-1 holds 10000.00");
        assertThat(s.reasonCode()).isEqualTo("FUNDS_LOCKED");
        assertThat(s.reasonMessage()).startsWith("This payment needs money you have locked.").doesNotContain("LIN-1");
    }

    /** #302: the refusal keeps its code and fixed words, and carries the one time payments open again; no other refusal carries it. */
    @Test
    void CO_302_aCoolingOffRefusalCarriesWhenPaymentsOpenAgain() {
        Instant opens = Instant.parse("2026-12-13T00:42:00Z");
        Dtos.Status s = Dtos.Status.of(new PaymentStatus("pmt_1", PaymentStatus.State.REJECTED, "SG_FAST_ACCOUNT", "a", "b",
                Money.ofMinor("SGD", 50_000), null, "COOLING_OFF_ACTIVE", "any upstream text", null, Instant.now(), null, null, opens));
        assertThat(s.reasonCode()).isEqualTo("COOLING_OFF_ACTIVE");
        assertThat(s.reasonMessage()).startsWith("Nothing was sent.").doesNotContain("upstream");
        assertThat(s.opensAt()).isEqualTo(opens);
        assertThat(of("LIMIT_EXCEEDED", "x").opensAt()).isNull();
    }

    /** #304 (D-105): a held payment shows only the two times, only while PENDING, and a cancelled hold keeps neutral wording. */
    @Test
    void SCAM_304_aHeldPaymentShowsOnlyTheTwoTimes() {
        Instant callBackBy = Instant.parse("2026-12-14T11:42:00Z");
        Instant expires = Instant.parse("2026-12-15T12:42:00Z");
        var held = new PaymentStatus.Hold(callBackBy, expires);
        Dtos.Status pending = Dtos.Status.of(new PaymentStatus("pmt_1", PaymentStatus.State.PENDING, "SG_FAST_ACCOUNT", "a", "b",
                Money.ofMinor("SGD", 50_000), null, null, null, null, Instant.now(), null, null, null, held));
        assertThat(pending.hold()).isEqualTo(new Dtos.Hold(callBackBy, expires));
        assertThat(pending.toString().toLowerCase()).doesNotContain("scam", "fraud", "risk", "score");

        Dtos.Status done = Dtos.Status.of(new PaymentStatus("pmt_1", PaymentStatus.State.REJECTED, "SG_FAST_ACCOUNT", "a", "b",
                Money.ofMinor("SGD", 50_000), null, "HOLD_CANCELLED", "upstream text", null, Instant.now(), null, null, null, held));
        assertThat(done.hold()).isNull();
        assertThat(done.reasonCode()).isEqualTo("HOLD_CANCELLED");
        assertThat(done.reasonMessage()).startsWith("This payment was cancelled.").doesNotContain("upstream");
    }
}
