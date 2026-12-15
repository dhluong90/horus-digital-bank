package com.horus.bap.paymentprocess.domain.model;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import java.time.Instant;
import java.time.LocalTime;
import java.time.ZoneId;
import java.time.ZonedDateTime;
import org.junit.jupiter.api.Test;

/** D-105: the call-back time counts hours inside call hours (08:00 to 21:00 Singapore); the expiry is plain clock time. */
class CallBackScheduleTest {

    private static final ZoneId SGT = ZoneId.of("Asia/Singapore");
    private final CallBackSchedule schedule = new CallBackSchedule(LocalTime.of(8, 0), LocalTime.of(21, 0), SGT);

    private static Instant at(int day, int hour, int minute) {
        return ZonedDateTime.of(2026, 12, day, hour, minute, 0, 0, SGT).toInstant();
    }

    @Test
    void aHoldInTheMorningIsCalledFourHoursLater() {
        assertThat(schedule.callBackBy(at(14, 10, 0), 4)).isEqualTo(at(14, 14, 0));
    }

    /** Held at 8:42 pm: 18 minutes of call time are left, so the other 3 hours 42 minutes run from 08:00 the next morning. */
    @Test
    void aHoldLateInTheEveningCarriesOverToTheNextMorning() {
        assertThat(schedule.callBackBy(at(14, 20, 42), 4)).isEqualTo(at(15, 11, 42));
    }

    @Test
    void aHoldAfterClosingCountsFromTheNextOpening() {
        assertThat(schedule.callBackBy(at(14, 23, 30), 4)).isEqualTo(at(15, 12, 0));
    }

    @Test
    void aHoldBeforeOpeningCountsFromOpening() {
        assertThat(schedule.callBackBy(at(14, 3, 15), 4)).isEqualTo(at(14, 12, 0));
    }

    @Test
    void aHoldThatEndsExactlyAtClosingIsCalledAtClosing() {
        assertThat(schedule.callBackBy(at(14, 17, 0), 4)).isEqualTo(at(14, 21, 0));
    }

    @Test
    void theExpiryIsTwentyFourHoursOfPlainClockTime() {
        assertThat(CallBackSchedule.holdExpiresAt(at(14, 20, 42), 24)).isEqualTo(at(15, 20, 42));
    }

    @Test
    void callHoursMustCloseAfterTheyOpen() {
        assertThatThrownBy(() -> new CallBackSchedule(LocalTime.of(21, 0), LocalTime.of(8, 0), SGT))
                .isInstanceOf(IllegalArgumentException.class);
    }
}
