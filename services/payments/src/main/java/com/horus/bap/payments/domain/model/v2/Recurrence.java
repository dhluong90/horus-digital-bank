package com.horus.bap.payments.domain.model.v2;

import java.time.LocalDate;

/**
 * When the occurrences of a standing instruction fall (ADR-0009). Occurrence n of a plan that starts on {@code first} is counted
 * from {@code first}, never from the previous occurrence, so a monthly plan that starts on the 31st stays on the month's last day
 * (28 February, then 31 March) and a holiday that moves one run does not move the next. The plan keeps its own date (D-111); the
 * calendar moves only the day a run executes.
 *
 * @param count   number of occurrences, the first included; null for no limit
 * @param endDate no occurrence after this date; null for none
 */
public record Recurrence(Frequency frequency, int interval, Integer count, LocalDate endDate, BusinessCalendar.Rule rule) {

    public enum Frequency { DAILY, WEEKLY, MONTHLY, YEARLY }

    public Recurrence {
        if (frequency == null) {
            throw new IllegalArgumentException("frequency is required");
        }
        if (interval < 1) {
            throw new IllegalArgumentException("interval must be at least 1");
        }
        if (count != null && count < 1) {
            throw new IllegalArgumentException("count must be at least 1");
        }
        rule = rule == null ? BusinessCalendar.Rule.FOLLOWING : rule;
    }

    /** The plan date of occurrence {@code n} (1 is {@code first}). */
    public LocalDate dateOf(LocalDate first, int n) {
        long steps = (long) (n - 1) * interval;
        return switch (frequency) {
            case DAILY -> first.plusDays(steps);
            case WEEKLY -> first.plusWeeks(steps);
            case MONTHLY -> first.plusMonths(steps);
            case YEARLY -> first.plusYears(steps);
        };
    }

    /** True when occurrence {@code n} still belongs to the plan: inside the count and not past the end date. */
    public boolean exists(LocalDate first, int n) {
        if (n < 1 || count != null && n > count) {
            return false;
        }
        return endDate == null || !dateOf(first, n).isAfter(endDate);
    }
}
