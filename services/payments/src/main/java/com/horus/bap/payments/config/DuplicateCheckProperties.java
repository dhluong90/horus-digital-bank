package com.horus.bap.payments.config;

import jakarta.validation.constraints.NotNull;
import java.time.Duration;
import org.springframework.boot.context.properties.ConfigurationProperties;
import org.springframework.boot.context.properties.bind.DefaultValue;
import org.springframework.validation.annotation.Validated;

/**
 * Duplicate payment check (#303). The window itself is a bank-profile value held by the Process layer (D-103) and arrives on each call;
 * this service only refuses a window longer than {@code maxWindow}, so a typo cannot make every payment of a day look like a repeat.
 *
 * @param maxWindow longest window a caller may ask for; default one day
 */
@Validated
@ConfigurationProperties("payments.duplicate-check")
public record DuplicateCheckProperties(@NotNull @DefaultValue("P1D") Duration maxWindow) {

    public DuplicateCheckProperties {
        if (maxWindow != null && (maxWindow.isNegative() || maxWindow.isZero())) {
            throw new IllegalArgumentException("payments.duplicate-check.max-window must be positive");
        }
    }
}
