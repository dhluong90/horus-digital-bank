package com.horus.bap.iam.config;

import jakarta.validation.Valid;
import jakarta.validation.constraints.Max;
import jakarta.validation.constraints.Min;
import jakarta.validation.constraints.NotEmpty;
import java.time.Duration;
import java.util.List;
import org.springframework.boot.context.properties.ConfigurationProperties;
import org.springframework.boot.context.properties.bind.DefaultValue;
import org.springframework.validation.annotation.Validated;

/**
 * Customer step-up settings. When step-up is needed is decided by the rule sets of the acting service, not here.
 *
 * @param challengeTtl           how long the customer has to pass a challenge
 * @param tokenTtl               how long a passed step-up may wait before the acting service uses it
 * @param maxAttempts            wrong proofs allowed before the challenge locks
 * @param rateWindow             window for counting new challenges per customer
 * @param maxChallengesPerWindow new challenges a customer may start within the window
 * @param actions                actions a challenge may be bound to
 * @param methods                methods offered; the first is the default
 * @param simulated              the demo verifier, used when no other StepUpProofVerifier bean exists
 */
@Validated
@ConfigurationProperties("horus.iam.step-up")
public record StepUpProperties(
        @DefaultValue("3m") Duration challengeTtl,
        @DefaultValue("2m") Duration tokenTtl,
        @DefaultValue("5") @Min(1) @Max(10) int maxAttempts,
        @DefaultValue("15m") Duration rateWindow,
        @DefaultValue("10") @Min(1) int maxChallengesPerWindow,
        @DefaultValue({"PAYMENT_ORDER_SIGN", "PAYEE_ADD", "PROXY_REGISTER", "PROXY_REMOVE"}) @NotEmpty List<String> actions,
        @DefaultValue({"PASSKEY", "SMS_OTP"}) @NotEmpty List<String> methods,
        @DefaultValue @Valid Simulated simulated) {

    /** @param code the demo code; set it from the environment, never in a file. Blank refuses every proof. */
    public record Simulated(String code) {
    }
}
