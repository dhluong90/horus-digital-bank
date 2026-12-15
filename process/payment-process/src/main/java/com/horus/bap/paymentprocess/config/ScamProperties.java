package com.horus.bap.paymentprocess.config;

import jakarta.validation.constraints.Max;
import jakarta.validation.constraints.Min;
import jakarta.validation.constraints.NotBlank;
import java.time.LocalTime;
import org.springframework.boot.context.properties.ConfigurationProperties;
import org.springframework.boot.context.properties.bind.DefaultValue;
import org.springframework.validation.annotation.Validated;

/**
 * Scam scoring and the call-back hold (#304, D-103, D-105). Mirrors the bank profile: {@code enabled} is {@code features.scamHold},
 * {@code warnScore} and {@code holdScore} are {@code scam.warnScore} and {@code scam.holdScore}, {@code callBackHours} and
 * {@code expiryHours} are {@code scamHold.callBackHours} and {@code scamHold.expiryHours}.
 *
 * @param enabled              the {@code scamHold} feature; off asks nobody and the score never reaches a payment
 * @param warnScore            points from which the payment is asked to be confirmed again (step-up); our first cut
 * @param holdScore            points from which the payment is held for a call-back; our first cut, tuned before a pilot
 * @param velocityWindowHours  hours back in which this customer's earlier payments count towards velocity
 * @param callBackHours        hours of call time after the hold by which the bank will call (D-105 default 4)
 * @param expiryHours          hours after the hold at which an unanswered hold cancels the payment (D-105 default 24)
 * @param callOpens            start of the call hours, local time
 * @param callCloses           end of the call hours, local time
 * @param callZone             zone of the call hours
 * @param fraudUrl             base URL of the fraud adapter
 */
@Validated
@ConfigurationProperties("payment-process.scam")
public record ScamProperties(@DefaultValue("false") boolean enabled,
                             @Min(0) @Max(100) @DefaultValue("40") int warnScore,
                             @Min(1) @Max(100) @DefaultValue("70") int holdScore,
                             @Min(1) @DefaultValue("24") int velocityWindowHours,
                             @Min(1) @DefaultValue("4") int callBackHours,
                             @Min(1) @DefaultValue("24") int expiryHours,
                             @DefaultValue("08:00") LocalTime callOpens,
                             @DefaultValue("21:00") LocalTime callCloses,
                             @NotBlank @DefaultValue("Asia/Singapore") String callZone,
                             @NotBlank @DefaultValue("http://localhost:9093") String fraudUrl) {
}
