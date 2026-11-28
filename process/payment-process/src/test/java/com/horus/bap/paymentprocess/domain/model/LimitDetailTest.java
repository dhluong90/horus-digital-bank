package com.horus.bap.paymentprocess.domain.model;

import static org.assertj.core.api.Assertions.assertThat;

import com.horus.bap.commons.money.Money;
import java.time.Instant;
import org.junit.jupiter.api.Test;

class LimitDetailTest {

    private static LimitDecision.Detail detail(long dailyMinor, long usedMinor) {
        return new LimitDecision.Detail(Money.ofMinor("SGD", dailyMinor), Money.ofMinor("SGD", usedMinor), Instant.parse("2026-11-27T16:00:00Z"));
    }

    @Test
    void remainingIsTheDailyLimitLessWhatWasUsed() {
        // S$3,000 limit, S$1,200 sent today: S$1,800 left.
        assertThat(detail(300_000, 120_000).remaining()).isEqualTo(Money.ofMinor("SGD", 180_000));
    }

    @Test
    void remainingNeverGoesBelowZero() {
        assertThat(detail(300_000, 300_000).remaining()).isEqualTo(Money.zero("SGD"));
        assertThat(detail(300_000, 350_000).remaining()).isEqualTo(Money.zero("SGD"));
    }
}
