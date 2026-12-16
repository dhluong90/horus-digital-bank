package com.horus.bap.payments.config;

import jakarta.validation.Valid;
import jakarta.validation.constraints.Min;
import jakarta.validation.constraints.NotNull;
import java.time.Duration;
import org.springframework.boot.context.properties.ConfigurationProperties;
import org.springframework.boot.context.properties.bind.DefaultValue;
import org.springframework.validation.annotation.Validated;

/**
 * Billers (#310). The card and loan processor's billers join the bank's own list when {@code processorDirectory} is on; a bank with
 * no processor biller turns it off and never calls the core for a biller.
 *
 * @param processorDirectory whether the billers of the card and loan processor (core-acl) are part of the directory
 * @param figures            the budget against reading card and loan figures to find which references exist
 * @param processorCacheTtl  how long the processor's biller list is kept before the next read; an order never waits on the processor
 *                           inside its transaction, and a short TTL keeps a repeat of the same biller off the core
 */
@Validated
@ConfigurationProperties("payments.billers")
public record BillerProperties(@DefaultValue("true") boolean processorDirectory, @Valid @NotNull @DefaultValue Figures figures,
                               @NotNull @DefaultValue("PT30S") Duration processorCacheTtl) {

    public BillerProperties {
        if (processorCacheTtl != null && (processorCacheTtl.isNegative() || processorCacheTtl.compareTo(Duration.ofMinutes(10)) > 0)) {
            throw new IllegalArgumentException("payments.billers.processor-cache-ttl must be between zero and PT10M");
        }
    }


    /**
     * @param maxReads reads one customer may make in one window, counted per tenant; the next one answers 429
     * @param window   length of the fixed counting window
     */
    public record Figures(@Min(1) @DefaultValue("10") int maxReads, @NotNull @DefaultValue("PT1M") Duration window) {
        public Figures {
            if (window != null && window.toSeconds() < 1) {
                throw new IllegalArgumentException("payments.billers.figures.window must be at least one second");
            }
        }
    }
}
