package com.horus.bap.paymentprocess.config;

import jakarta.validation.Valid;
import jakarta.validation.constraints.Min;
import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.NotNull;
import jakarta.validation.constraints.Pattern;
import java.time.Duration;
import java.util.List;
import java.util.Map;
import java.util.stream.Stream;
import org.hibernate.validator.constraints.time.DurationMin;
import org.springframework.boot.context.properties.ConfigurationProperties;
import org.springframework.boot.context.properties.bind.DefaultValue;
import org.springframework.validation.annotation.Validated;

/**
 * How long the process waits for the customer's step-up before the order expires (#409, payment-flow-design: 300 s). The
 * engine timer of {@code payment-order} beats every five seconds (engine timers are literal); a beat expires the order
 * only when the window has passed, so the window is in effect rounded up to the next beat. Ceiling: 30 minutes, so a typo
 * cannot hold a daily-limit reservation for days.
 *
 * @param timeout default window
 * @param maxRefusedSigns refused signs (a token iam refused) one order accepts; the order then expires with
 *                        STEP_UP_ATTEMPTS_EXCEEDED, because payments has no state between PENDING_AUTH and EXPIRED
 * @param tokenPrefix prefix of a step-up token as iam issues it; anything else is refused before the process is told
 * @param requirementRetention how long a {@code prc_step_up_requirement} row is kept; every insert deletes older rows; at least the
 *                             longest wait of any tenant and the time in the list
 * @param tenants per-tenant windows keyed by tenant id
 * @param afterRelease how long the customer has when the bank let a held payment go (#716, D-155): they may have closed the app
 * @param notConfirmedListedFor how long a payment that was not confirmed in time stays in the customer's list
 * @param sendMargin time kept between the last possible confirmation and the end of the rate or of the name check, so the payment can
 *                   still be sent
 * @param messages the messages to the customer about a payment to confirm
 */
@Validated
@ConfigurationProperties("payment-process.step-up")
public record StepUpWaitProperties(@NotNull @DurationMin(seconds = 5) @DefaultValue("PT5M") Duration timeout,
                                   @NotBlank @DefaultValue("sut_") String tokenPrefix,
                                   @Min(1) @DefaultValue("3") int maxRefusedSigns,
                                   @NotNull @DurationMin(days = 1) @DefaultValue("P90D") Duration requirementRetention,
                                   Map<String, Duration> tenants,
                                   @NotNull @Valid @DefaultValue AfterRelease afterRelease,
                                   @NotNull @DefaultValue("PT24H") Duration notConfirmedListedFor,
                                   @NotNull @DefaultValue("PT5S") Duration sendMargin,
                                   @NotNull @Valid @DefaultValue Messages messages) {

    public static final Duration MAX = Duration.ofMinutes(30);
    /** The bounds of the wait after a release (D-155). */
    static final Duration RELEASE_MIN = Duration.ofMinutes(5);
    static final Duration RELEASE_MAX = Duration.ofHours(24);
    private static final Duration LISTED_MAX = Duration.ofDays(7);
    private static final Duration MARGIN_MAX = Duration.ofMinutes(1);

    /**
     * @param timeout default wait after a release, PT5M to PT24H
     * @param tenants per-tenant waits keyed by tenant id, within the same bounds
     */
    public record AfterRelease(@NotNull @DefaultValue("PT2H") Duration timeout, Map<String, Duration> tenants) {

        public AfterRelease {
            tenants = tenants == null ? Map.of() : Map.copyOf(tenants);
            between("after-release.timeout", timeout, RELEASE_MIN, RELEASE_MAX);
            tenants.forEach((id, d) -> between("after-release.tenants." + id, d, RELEASE_MIN, RELEASE_MAX));
        }
    }

    /**
     * @param waiting       sent when a released payment waits for the customer
     * @param notConfirmed  sent when a payment ended because it was not confirmed in time
     * @param retryBackoffs waits between tries when the message cannot be sent; then it is logged and the payment carries on
     */
    public record Messages(@NotNull @Valid @DefaultValue Waiting waiting, @NotNull @Valid @DefaultValue NotConfirmed notConfirmed,
                           @DefaultValue({"500ms", "2s", "5s"}) List<Duration> retryBackoffs) {

        public Messages {
            retryBackoffs = retryBackoffs == null ? List.of() : List.copyOf(retryBackoffs);
        }
    }

    /**
     * @param channel  PUSH, EMAIL, SMS or PUSH_AND_EMAIL
     * @param template the template name the notification adapter renders
     * @param text     the words; never an amount, a payee, a reason or a link
     */
    public record Waiting(@NotNull @Pattern(regexp = CHANNELS) @DefaultValue("PUSH") String channel,
                          @NotBlank @DefaultValue("payment-waiting") String template,
                          @NotBlank @DefaultValue("Your payment is waiting. Open the app to confirm it's you.") String text) {
    }

    /** The same three settings for the second message. */
    public record NotConfirmed(@NotNull @Pattern(regexp = CHANNELS) @DefaultValue("PUSH") String channel,
                               @NotBlank @DefaultValue("payment-not-confirmed") String template,
                               @NotBlank @DefaultValue("The time to confirm has passed. Nothing was sent.") String text) {
    }

    private static final String CHANNELS = "PUSH|EMAIL|SMS|PUSH_AND_EMAIL";

    private static void between(String name, Duration d, Duration min, Duration max) {
        if (d == null || d.compareTo(min) < 0 || d.compareTo(max) > 0) {
            throw new IllegalArgumentException("payment-process.step-up." + name + " must be between " + min + " and " + max + ", was " + d);
        }
    }

    public StepUpWaitProperties {
        tenants = tenants == null ? Map.of() : Map.copyOf(tenants);
        if (timeout != null && timeout.compareTo(MAX) > 0) {
            throw new IllegalArgumentException("payment-process.step-up.timeout must be at most " + MAX + ", was " + timeout);
        }
        between("not-confirmed-listed-for", notConfirmedListedFor, Duration.ofMinutes(5), LISTED_MAX);
        between("send-margin", sendMargin, Duration.ZERO, MARGIN_MAX);
        tenants.forEach((id, d) -> {
            if (d == null || d.compareTo(Duration.ofSeconds(5)) < 0 || d.compareTo(MAX) > 0) {
                throw new IllegalArgumentException("payment-process.step-up.tenants." + id + " must be between PT5S and " + MAX);
            }
        });
        if (requirementRetention != null && timeout != null) {
            Duration longest = Stream.of(Stream.of(timeout, afterRelease.timeout()), tenants.values().stream(),
                    afterRelease.tenants().values().stream()).flatMap(d -> d).max(Duration::compareTo).orElseThrow();
            if (requirementRetention.compareTo(longest.plus(notConfirmedListedFor)) < 0) {
                throw new IllegalArgumentException("payment-process.step-up.requirement-retention must outlast the longest wait of any tenant ("
                        + longest + ") and the time in the list (" + notConfirmedListedFor + "), was " + requirementRetention);
            }
        }
    }

    public Duration windowFor(String tenantId, boolean released) {
        Duration d = tenantId == null ? null : (released ? afterRelease.tenants() : tenants).get(tenantId);
        return d != null ? d : released ? afterRelease.timeout() : timeout;
    }
}
