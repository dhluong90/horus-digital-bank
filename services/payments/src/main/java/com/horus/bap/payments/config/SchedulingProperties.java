package com.horus.bap.payments.config;

import jakarta.validation.Valid;
import jakarta.validation.constraints.Max;
import jakarta.validation.constraints.Min;
import jakarta.validation.constraints.NotNull;
import java.time.DayOfWeek;
import java.time.Duration;
import java.time.LocalDate;
import java.util.List;
import java.util.Set;
import org.springframework.boot.context.properties.ConfigurationProperties;
import org.springframework.boot.context.properties.bind.DefaultValue;
import org.springframework.validation.annotation.Validated;

/**
 * Scheduled and recurring payments (#311, #312, D-089, D-111). Which payment types accept a date or a recurrence is the type's own
 * {@code schedule} setting ({@code payments.v2.payment-types.<type>.schedule}); this holds the calendar and the two jobs.
 *
 * @param weekend      the days of the week that are not working days
 * @param holidays     the dates that are not working days; the bank's operations keep the list for the calendar its profile names
 * @param calendarThrough the last date the holiday list covers; a date rolled past it is logged as a warning, because holidays there are unknown
 * @param maxDaysAhead how far ahead a payment may be dated
 * @param catchUpDays  after an outage, an occurrence still due within this many days of its run day is paid late; an older one is marked
 *                     missed with {@code payments.standing-instruction.occurrence-missed.v1} and is not paid
 * @param referenceRetention how long after a plan stops or completes its sealed bill reference may stay before the sweep deletes it
 * @param activation   the job that starts a scheduled order on its day
 * @param occurrences  the job that announces the occurrences of standing instructions on their day
 */
@Validated
@ConfigurationProperties("payments.scheduling")
public record SchedulingProperties(@NotNull @DefaultValue({"SATURDAY", "SUNDAY"}) Set<DayOfWeek> weekend,
                                   @NotNull @DefaultValue List<LocalDate> holidays,
                                   LocalDate calendarThrough,
                                   @Min(1) @Max(1100) @DefaultValue("366") int maxDaysAhead,
                                   @Min(0) @Max(365) @DefaultValue("3") int catchUpDays,
                                   @NotNull @DefaultValue("P7D") Duration referenceRetention,
                                   @Valid @NotNull @DefaultValue Job activation,
                                   @Valid @NotNull @DefaultValue Job occurrences) {

    /**
     * @param enabled      runs the job; a replica that should not run it sets false
     * @param interval     pause between two runs
     * @param initialDelay wait after start-up before the first run
     * @param batch        most items one run handles
     */
    public record Job(@DefaultValue("true") boolean enabled, @NotNull @DefaultValue("PT30S") Duration interval,
                      @NotNull @DefaultValue("PT30S") Duration initialDelay, @Min(1) @Max(1000) @DefaultValue("100") int batch) {
    }
}
