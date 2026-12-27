package com.horus.bap.payments.config;

import jakarta.validation.constraints.Max;
import jakarta.validation.constraints.Min;
import jakarta.validation.constraints.NotNull;
import java.time.Duration;
import java.time.LocalTime;
import org.springframework.boot.context.properties.ConfigurationProperties;
import org.springframework.boot.context.properties.bind.DefaultValue;
import org.springframework.validation.annotation.Validated;

/**
 * The daily match with the hub (#734). Every figure is a bank's choice; the defaults are a start, not a rule of any bank.
 *
 * @param enabled      the timer runs; switch it off for a prepared demo or an acceptance run (an operator can still match a day by hand)
 * @param time         the time of day, in the bank's time zone ({@code payments.business-zone}), at which the day before is matched
 * @param catchUpDays  how many days back the timer looks for a day without a run after downtime (never before the timer first started)
 * @param retryEvery   the wait before the next try when the hub's report is missing or not complete
 * @param giveUpAfter  after this long past the set time, or past the first try when that was later (services back late), the day shows as "did not run" for operations
 * @param lease        how long a copy of the service owns a day it is matching, before another copy may take it over
 * @param tick         how often the timer looks for a day that is due
 */
@Validated
@ConfigurationProperties("payments.ops.match-schedule")
public record MatchScheduleProperties(@DefaultValue("true") boolean enabled, @NotNull @DefaultValue("06:00") LocalTime time,
                                      @Min(1) @Max(7) @DefaultValue("3") int catchUpDays,
                                      @NotNull @DefaultValue("PT15M") Duration retryEvery, @NotNull @DefaultValue("PT2H") Duration giveUpAfter,
                                      @NotNull @DefaultValue("PT10M") Duration lease, @NotNull @DefaultValue("PT1M") Duration tick) {
}
