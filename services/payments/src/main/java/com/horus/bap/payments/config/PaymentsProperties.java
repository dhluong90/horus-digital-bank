package com.horus.bap.payments.config;

import jakarta.validation.constraints.NotBlank;
import org.springframework.boot.context.properties.ConfigurationProperties;
import org.springframework.boot.context.properties.bind.DefaultValue;
import org.springframework.validation.annotation.Validated;

/**
 * Settings of the payments service.
 *
 * @param businessZone time zone that decides which calendar day an order belongs to, for the daily total (IANA name)
 */
@Validated
@ConfigurationProperties("payments")
record PaymentsProperties(@NotBlank @DefaultValue("Asia/Singapore") String businessZone) {
}
