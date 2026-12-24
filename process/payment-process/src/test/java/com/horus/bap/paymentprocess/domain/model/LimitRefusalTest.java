package com.horus.bap.paymentprocess.domain.model;

import static org.assertj.core.api.Assertions.assertThat;

import com.horus.bap.commons.money.Money;
import com.horus.bap.paymentprocess.domain.model.LimitRefusal.RuleLimits;
import org.junit.jupiter.api.Test;

/** #628: a refusal names the limit that binds and what can really be sent. The type allows S$200,000 a day, S$1,385 is used. */
class LimitRefusalTest {

    private static final Money TYPE = sgd(20_000_000);

    private static Money sgd(long minor) {
        return Money.ofMinor("SGD", minor);
    }

    private static LimitRefusal refuse(String code, long amount, Money rulePerPayment, LimitPosition position) {
        return LimitRefusal.of(code, "as refused", sgd(amount), new RuleLimits(TYPE, rulePerPayment, position.reserved()), position);
    }

    @Test
    void aCapForOnePaymentGivesTheCap() {
        LimitRefusal r = refuse("PER_PAYMENT_LIMIT_EXCEEDED", 21_000, TYPE, new LimitPosition(sgd(138_500), sgd(500_000), sgd(20_000), null));

        assertThat(r.reasonCode()).isEqualTo("PER_PAYMENT_LIMIT_EXCEEDED");
        assertThat(r.reasonMessage()).isEqualTo("as refused");
        assertThat(r.figures().sendable()).isEqualTo(sgd(20_000));
    }

    @Test
    void aCapForTheDayGivesWhatIsLeftOfTheCap() {
        LimitRefusal r = refuse("LIMIT_EXCEEDED", 30_000, null, new LimitPosition(sgd(138_500), sgd(150_000), null, null));

        assertThat(r.reasonCode()).isEqualTo("LIMIT_EXCEEDED");
        assertThat(r.figures()).isEqualTo(new LimitRefusal.Figures(sgd(150_000), sgd(138_500), null, sgd(11_500), false));
    }

    @Test
    void theCustomersOwnLimitBelowTheCapIsTheOneUsed() {
        LimitRefusal r = refuse("LIMIT_EXCEEDED", 30_000, null, new LimitPosition(sgd(138_500), sgd(500_000), sgd(400_000), sgd(140_000)));

        assertThat(r.figures().daily()).isEqualTo(sgd(140_000));
        assertThat(r.figures().sendable()).isEqualTo(sgd(1_500));
        assertThat(r.figures().ownLimit()).isTrue();
    }

    /** Raising the own limit would not help when a bank limit is as low, so it is not named as the customer's own. */
    @Test
    void anOwnLimitThatIsNotTheLowestIsNotNamedAsTheCustomersOwn() {
        assertThat(refuse("LIMIT_EXCEEDED", 30_000, null, new LimitPosition(sgd(138_500), sgd(140_000), null, sgd(140_000))).figures().ownLimit())
                .isFalse();
        assertThat(refuse("LIMIT_EXCEEDED", 30_000, null, new LimitPosition(sgd(138_500), sgd(140_000), null, sgd(150_000))).figures().ownLimit())
                .isFalse();
    }

    @Test
    void theTypesOwnLimitForOnePaymentBelowTheCapIsTheOneUsed() {
        LimitRefusal r = refuse("PER_PAYMENT_LIMIT_EXCEEDED", 90_000, sgd(80_000), new LimitPosition(sgd(0), null, sgd(100_000), null));

        assertThat(r.figures().perPayment()).isEqualTo(sgd(80_000));
        assertThat(r.figures().sendable()).isEqualTo(sgd(80_000));
    }

    @Test
    void nothingIsLeftOnceTheCapIsUsedUpAndTheDayIsNamed() {
        // S$210 is over S$200 for one payment too, but nothing at all can be sent today
        LimitRefusal r = refuse("PER_PAYMENT_LIMIT_EXCEEDED", 21_000, null, new LimitPosition(sgd(138_500), sgd(100_000), sgd(20_000), null));

        assertThat(r.reasonCode()).isEqualTo("LIMIT_EXCEEDED");
        assertThat(r.reasonMessage()).isEqualTo(
                "This payment is over your daily limit of SGD 1,000.00 for this type of payment. You have SGD 0.00 left today.");
        assertThat(r.figures().sendable()).isEqualTo(Money.zero("SGD"));
    }

    @Test
    void ordersNotYetReservedCountAsUsed() {
        LimitRefusal r = LimitRefusal.of("LIMIT_EXCEEDED", "m", sgd(30_000), new RuleLimits(sgd(100_000), null, sgd(80_000)),
                new LimitPosition(sgd(50_000), null, null, null));

        assertThat(r.figures().used()).isEqualTo(sgd(80_000));
        assertThat(r.figures().sendable()).isEqualTo(sgd(20_000));
    }

    @Test
    void noFigureIsGivenWhenTheLimitsAreUnknownOrNoLongerExplainTheRefusal() {
        RuleLimits rule = new RuleLimits(TYPE, null, sgd(0));
        assertThat(LimitRefusal.of("LIMIT_EXCEEDED", "m", sgd(21_000), rule, null)).isEqualTo(new LimitRefusal("LIMIT_EXCEEDED", "m", null));
        // the cap was raised in between
        assertThat(LimitRefusal.of("LIMIT_EXCEEDED", "m", sgd(21_000), rule, new LimitPosition(sgd(0), null, null, null)).figures()).isNull();
        // a cap in another currency cannot be compared
        assertThat(LimitRefusal.of("LIMIT_EXCEEDED", "m", sgd(21_000), rule,
                new LimitPosition(sgd(0), Money.ofMinor("USD", 100), null, null)).figures()).isNull();
    }

    @Test
    void anotherReasonPassesThroughUntouched() {
        assertThat(refuse("PAYMENT_TYPE_NOT_SUPPORTED", 21_000, null, new LimitPosition(sgd(0), sgd(100), sgd(100), null)))
                .isEqualTo(new LimitRefusal("PAYMENT_TYPE_NOT_SUPPORTED", "as refused", null));
    }
}
