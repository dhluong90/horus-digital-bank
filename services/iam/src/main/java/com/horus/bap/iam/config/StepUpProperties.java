package com.horus.bap.iam.config;

import jakarta.validation.Valid;
import jakarta.validation.constraints.Max;
import jakarta.validation.constraints.Min;
import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.NotEmpty;
import jakarta.validation.constraints.Size;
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
 * @param lockoutWindow          window for counting locked challenges per customer
 * @param maxLockedChallenges    locked challenges within the window after which the customer may start no new step-up
 * @param bindingKey             HMAC key for the binding facts, at least 32 characters; set it from the environment or a vault
 * @param actions                actions a challenge may be bound to
 * @param methods                methods offered; the first is the default
 * @param amountBoundActions     actions whose shown amount and currency must match the signed facts; iam derives or refuses (422)
 * @param currencyFact           binding fact that holds the currency for those actions
 * @param amountFact             binding fact that holds the amount in minor units for those actions
 * @param simulated              the demo verifier, registered only under the {@code simulator} profile
 */
@Validated
@ConfigurationProperties("horus.iam.step-up")
public record StepUpProperties(
        @DefaultValue("3m") Duration challengeTtl,
        @DefaultValue("2m") Duration tokenTtl,
        @DefaultValue("5") @Min(1) @Max(10) int maxAttempts,
        @DefaultValue("15m") Duration rateWindow,
        @DefaultValue("10") @Min(1) int maxChallengesPerWindow,
        @DefaultValue("24h") Duration lockoutWindow,
        @DefaultValue("3") @Min(1) int maxLockedChallenges,
        @NotBlank @Size(min = 32) String bindingKey,
        @DefaultValue({"PAYMENT_ORDER_SIGN", "PAYEE_ADD", "PAYEE_RENAME", "PAYEE_DELETE", "PROXY_REGISTER", "PROXY_REMOVE", "MONEY_LOCK_UNLOCK", "CUSTOMER_LIMIT_RAISE", "RECALL_REQUEST", "STANDING_INSTRUCTION_AMOUNT_RAISE", "MANDATE_APPROVE", "MANDATE_LIMIT_RAISE", "MANDATE_CANCEL"}) @NotEmpty List<String> actions,
        @DefaultValue({"PASSKEY", "SMS_OTP"}) @NotEmpty List<String> methods,
        @DefaultValue({"PAYMENT_ORDER_SIGN", "RECALL_REQUEST", "STANDING_INSTRUCTION_AMOUNT_RAISE", "MANDATE_APPROVE", "MANDATE_LIMIT_RAISE"}) List<String> amountBoundActions,
        @DefaultValue("currency") @NotBlank String currencyFact,
        @DefaultValue("amountMinor") @NotBlank String amountFact,
        @DefaultValue @Valid Simulated simulated) {

    /** @param code the demo code; allowed only under the simulator profile (SimulatorGuard). Blank refuses every proof. */
    public record Simulated(String code) {
    }
}
