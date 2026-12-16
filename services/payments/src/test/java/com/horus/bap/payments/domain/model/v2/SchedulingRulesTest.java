package com.horus.bap.payments.domain.model.v2;

import static org.assertj.core.api.Assertions.assertThat;

import com.horus.bap.commons.money.Money;
import com.horus.bap.payments.domain.model.v2.BusinessCalendar.Rule;
import java.time.DayOfWeek;
import java.time.Instant;
import java.time.LocalDate;
import java.util.Map;
import java.util.Set;
import org.junit.jupiter.api.Test;

/** The calendar and the recurrence rules of scheduled payments (D-111, #311, #312). */
class SchedulingRulesTest {

    /** Saturday and Sunday are off; Christmas Day 2026 (a Friday) and New Year's Day 2027 (a Friday) are holidays. */
    static final BusinessCalendar SG = new BusinessCalendar(Set.of(DayOfWeek.SATURDAY, DayOfWeek.SUNDAY),
            Set.of(LocalDate.parse("2026-12-25"), LocalDate.parse("2027-01-01")));

    @Test
    void aSaturdayRollsToTheNextWorkingDayAndAWorkingDayStays() {
        assertThat(SG.roll(LocalDate.parse("2026-12-19"), Rule.FOLLOWING)).isEqualTo(LocalDate.parse("2026-12-21"));
        assertThat(SG.roll(LocalDate.parse("2026-12-18"), Rule.FOLLOWING)).isEqualTo(LocalDate.parse("2026-12-18"));
    }

    @Test
    void aHolidayBeforeTheWeekendRollsOverTheWholeBreak() {
        // Friday 25 Dec is a holiday, so the next working day is Monday 28 Dec.
        assertThat(SG.roll(LocalDate.parse("2026-12-25"), Rule.FOLLOWING)).isEqualTo(LocalDate.parse("2026-12-28"));
        assertThat(SG.roll(LocalDate.parse("2026-12-25"), Rule.PRECEDING)).isEqualTo(LocalDate.parse("2026-12-24"));
    }

    @Test
    void modifiedFollowingStaysInTheMonth() {
        // Saturday 31 Jul 2027 would roll into August, so it goes back to Friday 30 Jul.
        assertThat(SG.roll(LocalDate.parse("2027-07-31"), Rule.MODIFIED_FOLLOWING)).isEqualTo(LocalDate.parse("2027-07-30"));
        assertThat(SG.roll(LocalDate.parse("2027-07-03"), Rule.MODIFIED_FOLLOWING)).isEqualTo(LocalDate.parse("2027-07-05"));
    }

    @Test
    void aMonthlyPlanFromThe31stKeepsItsOwnDateEveryMonth() {
        Recurrence monthly = new Recurrence(Recurrence.Frequency.MONTHLY, 1, 4, null, null);
        LocalDate first = LocalDate.parse("2027-01-31");
        assertThat(monthly.dateOf(first, 2)).isEqualTo(LocalDate.parse("2027-02-28"));
        assertThat(monthly.dateOf(first, 3)).isEqualTo(LocalDate.parse("2027-03-31"));
        assertThat(monthly.dateOf(first, 4)).isEqualTo(LocalDate.parse("2027-04-30"));
    }

    @Test
    void thePlanEndsAtItsCountOrItsEndDate() {
        LocalDate first = LocalDate.parse("2027-01-04");
        Recurrence three = new Recurrence(Recurrence.Frequency.WEEKLY, 1, 3, null, null);
        assertThat(three.exists(first, 3)).isTrue();
        assertThat(three.exists(first, 4)).isFalse();
        Recurrence until = new Recurrence(Recurrence.Frequency.WEEKLY, 1, null, LocalDate.parse("2027-01-18"), null);
        assertThat(until.exists(first, 3)).isTrue(); // 18 Jan is the end date itself
        assertThat(until.exists(first, 4)).isFalse();
    }

    @Test
    void aPlanKeepsItsDateWhenOneRunIsMovedByAHoliday() {
        // Monthly on the 1st from Dec 2026: January 1st 2027 is a holiday, so that run executes on Monday 4 Jan; Feb 1st is not moved by it.
        Recurrence monthly = new Recurrence(Recurrence.Frequency.MONTHLY, 1, 3, null, Rule.FOLLOWING);
        StandingInstruction plan = StandingInstruction.start("bank-a", "sti_01JD0000000000000000000001", "C-1001", "SG_INTERNAL_OWN",
                "acc-1", Money.ofMinor("SGD", 50000), Map.of("kind", "ACCOUNT", "accountNumber", "100-300001-1"), "Rent", null, monthly,
                LocalDate.parse("2026-12-01"), SG, Instant.parse("2026-11-20T00:00:00Z"));
        assertThat(plan.nextOccurrence()).isEqualTo(2);
        assertThat(plan.nextRun()).isEqualTo(LocalDate.parse("2027-01-04"));
        StandingInstruction after = plan.afterOccurrence(SG, Instant.parse("2027-01-04T00:00:00Z"));
        assertThat(after.nextOccurrence()).isEqualTo(3);
        assertThat(after.nextRun()).isEqualTo(LocalDate.parse("2027-02-01"));
        StandingInstruction done = after.afterOccurrence(SG, Instant.parse("2027-02-01T00:00:00Z"));
        assertThat(done.status()).isEqualTo(StandingInstruction.Status.COMPLETED);
        assertThat(done.nextRun()).isNull();
    }
}
