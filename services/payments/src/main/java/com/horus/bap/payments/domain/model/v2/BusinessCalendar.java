package com.horus.bap.payments.domain.model.v2;

import java.time.DayOfWeek;
import java.time.LocalDate;
import java.util.Set;

/**
 * The working days of the bank's calendar (D-111): every day except the weekend days and the listed holidays. A date that is not a
 * working day moves by the rule the order or plan names; the default is FOLLOWING, the next working day.
 */
public record BusinessCalendar(Set<DayOfWeek> weekend, Set<LocalDate> holidays, LocalDate coveredThrough) {

    /** What happens to a date that is not a working day. */
    public enum Rule { FOLLOWING, PRECEDING, MODIFIED_FOLLOWING }

    /** Looks no further than this many days for a working day, so a calendar that is all holidays cannot loop. */
    private static final int HORIZON_DAYS = 31;

    /** @param coveredThrough the last date the holiday list is known to cover, or null; past it every holiday looks like a working day */
    public BusinessCalendar {
        weekend = Set.copyOf(weekend);
        holidays = Set.copyOf(holidays);
    }

    public BusinessCalendar(Set<DayOfWeek> weekend, Set<LocalDate> holidays) {
        this(weekend, holidays, null);
    }

    /** False when the date is past the end of the holiday list, so a holiday there would go unnoticed. */
    public boolean covers(LocalDate d) {
        return coveredThrough == null || !d.isAfter(coveredThrough);
    }

    /** A calendar where every day works; used where no calendar is configured. */
    public static BusinessCalendar everyDay() {
        return new BusinessCalendar(Set.of(), Set.of());
    }

    public boolean isWorkingDay(LocalDate d) {
        return !weekend.contains(d.getDayOfWeek()) && !holidays.contains(d);
    }

    /** The date itself when it works, else the date the rule moves it to. */
    public LocalDate roll(LocalDate d, Rule rule) {
        if (isWorkingDay(d)) {
            return d;
        }
        return switch (rule) {
            case FOLLOWING -> step(d, 1);
            case PRECEDING -> step(d, -1);
            case MODIFIED_FOLLOWING -> {
                LocalDate next = step(d, 1);
                yield next.getMonth() == d.getMonth() ? next : step(d, -1);
            }
        };
    }

    private LocalDate step(LocalDate d, int direction) {
        LocalDate c = d;
        for (int i = 0; i < HORIZON_DAYS; i++) {
            c = c.plusDays(direction);
            if (isWorkingDay(c)) {
                return c;
            }
        }
        return d;
    }
}
