package com.horus.bap.paymentsbff.config;

import jakarta.validation.constraints.NotEmpty;
import java.util.LinkedHashMap;
import java.util.Map;
import org.springframework.boot.context.properties.ConfigurationProperties;
import org.springframework.validation.annotation.Validated;

/**
 * The ways to pay the app can offer, in the order the app shows them: each channel type of {@code createPayment} to the payments
 * payment type (a code of the bank profile's {@code paymentTypes}) that decides whether it is available. A new type reaches the app
 * by adding a line here, not code (#191, #340).
 *
 * @param channelTypes channel type to profile payment type; the order of the file is kept
 */
@Validated
@ConfigurationProperties("payments-bff.methods")
public record MethodsProperties(@NotEmpty Map<String, String> channelTypes) {

    public MethodsProperties {
        channelTypes = java.util.Collections.unmodifiableMap(new LinkedHashMap<>(channelTypes));
    }
}
