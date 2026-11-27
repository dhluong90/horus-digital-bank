package com.horus.bap.paymentprocess.config;

import jakarta.validation.constraints.NotNull;
import java.time.ZoneId;
import org.springframework.boot.context.properties.ConfigurationProperties;
import org.springframework.boot.context.properties.bind.DefaultValue;
import org.springframework.validation.annotation.Validated;

/**
 * How the daily limit is read by the customer.
 *
 * @param zone the time zone in which a day ends; the limit resets at the next midnight there
 */
@Validated
@ConfigurationProperties("payment-process.limit")
public record LimitProperties(@NotNull @DefaultValue("Asia/Singapore") ZoneId zone) {
}
