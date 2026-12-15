package com.horus.bap.payments.config;

import jakarta.validation.constraints.Max;
import jakarta.validation.constraints.Min;
import org.springframework.boot.context.properties.ConfigurationProperties;
import org.springframework.boot.context.properties.bind.DefaultValue;
import org.springframework.validation.annotation.Validated;

/**
 * Call-back holds (#304). The hold times themselves are not here: payment-process computes {@code callBackBy} and {@code holdExpiresAt}
 * from the bank profile ({@code scamHold.*}, D-105) and sends them with the hold.
 *
 * @param expirySweep whether the job that expires holds past their time runs; {@code :settle} expires them when off
 * @param batch       most holds one run expires
 */
@Validated
@ConfigurationProperties("payments.callback-hold")
public record CallBackHoldProperties(@DefaultValue("true") boolean expirySweep, @DefaultValue("50") @Min(1) @Max(1000) int batch) {
}
