package com.horus.bap.paymentprocess.domain.model;

import java.time.LocalDate;
import java.util.LinkedHashMap;
import java.util.Map;

/**
 * When a payment runs and whether it repeats (#311, #312). {@code executionDate} is the day the customer asked for; payments rolls a
 * weekend or holiday to the next working day (D-111). A recurrence is described by the frequency with an optional count or end date;
 * an occurrence of an existing plan names the plan and its number instead. All fields are optional: an empty spec is a payment for today.
 */
public record ScheduleSpec(LocalDate executionDate, String frequency, Integer interval, Integer count, LocalDate endDate,
                           String businessDayRule, String standingInstructionId, Integer occurrence) {

    public static final String EXECUTION_DATE = "requestedExecutionDate";
    public static final String FREQUENCY = "recurrenceFrequency";
    public static final String INTERVAL = "recurrenceInterval";
    public static final String COUNT = "recurrenceCount";
    public static final String END_DATE = "recurrenceEndDate";
    public static final String RULE = "recurrenceRule";
    public static final String INSTRUCTION_ID = "standingInstructionId";
    public static final String OCCURRENCE = "scheduleOccurrence";

    public boolean isEmpty() {
        return executionDate == null && frequency == null && standingInstructionId == null;
    }

    public boolean recurs() {
        return frequency != null;
    }

    /** The case attributes that carry this spec: only what is set. */
    public Map<String, String> toAttrs() {
        Map<String, String> m = new LinkedHashMap<>();
        put(m, EXECUTION_DATE, executionDate);
        put(m, FREQUENCY, frequency);
        put(m, INTERVAL, interval);
        put(m, COUNT, count);
        put(m, END_DATE, endDate);
        put(m, RULE, businessDayRule);
        put(m, INSTRUCTION_ID, standingInstructionId);
        put(m, OCCURRENCE, occurrence);
        return m;
    }

    public static ScheduleSpec fromAttrs(Map<String, String> a) {
        return new ScheduleSpec(date(a.get(EXECUTION_DATE)), a.get(FREQUENCY), number(a.get(INTERVAL)), number(a.get(COUNT)),
                date(a.get(END_DATE)), a.get(RULE), a.get(INSTRUCTION_ID), number(a.get(OCCURRENCE)));
    }

    private static void put(Map<String, String> m, String key, Object value) {
        if (value != null && !value.toString().isBlank()) {
            m.put(key, value.toString());
        }
    }

    private static LocalDate date(String s) {
        return s == null || s.isBlank() ? null : LocalDate.parse(s);
    }

    private static Integer number(String s) {
        return s == null || s.isBlank() ? null : Integer.valueOf(s);
    }
}
