package com.horus.bap.payments.config;

import jakarta.validation.constraints.Max;
import jakarta.validation.constraints.Min;
import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.NotNull;
import java.time.Duration;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import org.springframework.boot.context.properties.ConfigurationProperties;
import org.springframework.boot.context.properties.bind.DefaultValue;
import org.springframework.validation.annotation.Validated;

/**
 * M4 settings: recall, activity and alert wording (#318 to #322). Every business value is here, not in code; the defaults are the
 * values decided for the digital bank (D-113, D-116) and a bank profile overrides them.
 */
@Validated
public final class M4Properties {

    private M4Properties() {
    }

    /**
     * Recall (D-113).
     *
     * @param windowDays     days from settlement in which a recall may be asked for; older cases are a dispute (default 30)
     * @param allowedKinds   payment type to the creditor kind that may be recalled: Pay Anyone by account and a PayNow proxy
     * @param reasons        customer reason to the ISO 20022 camt.056 code sent to the hub
     * @param maxEvidence    longest evidence text kept and sent as additional information (the hub accepts 105)
     * @param enabled        the {@code recalls} feature switch of the bank profile ({@code features.recalls}); off refuses a new request
     *                       with 422 RECALL_NOT_ALLOWED, while open cases are still decided, sent and drained (ADR-0013)
     * @param linkedCustomerClaim the operator token claim that lists the customer ids the operator is also (an employee who banks
     *                       with us); four eyes refuses an operator whose list holds the customer who asked, and refuses one whose
     *                       token has no such claim, because it cannot tell
     * @param noLinkMarker   the value of that claim for an operator who is no customer
     */
    @Validated
    @ConfigurationProperties("payments.recall")
    public record Recall(@Min(1) @Max(365) @DefaultValue("30") int windowDays, Map<String, String> allowedKinds,
                         Map<String, String> reasons, @Min(0) @Max(105) @DefaultValue("105") int maxEvidence,
                         @DefaultValue("true") boolean enabled, @NotBlank @DefaultValue("linked_customer_id") String linkedCustomerClaim,
                         @NotBlank @DefaultValue("NONE") String noLinkMarker) {

        public Recall {
            allowedKinds = allowedKinds == null || allowedKinds.isEmpty()
                    ? Map.of("SG_FAST_ACCOUNT", "ACCOUNT", "SG_P2P", "PROXY") : Map.copyOf(allowedKinds);
            reasons = reasons == null || reasons.isEmpty()
                    ? Map.of("MISTAKE", "AC03", "WRONG_AMOUNT", "AM09", "OTHER", "CUST") : Map.copyOf(reasons);
        }
    }

    /**
     * Retry of an approved recall the hub has not taken (#319). A case stays APPROVED while the hub is down; the sweeper asks again
     * with the case id as key, waits longer after each failure, and after {@code maxAttempts} failures stops and publishes
     * {@code payments.recall.stuck.v1} for an operator to act on.
     *
     * @param enabled      runs the scheduled sweeper; off leaves only the manual send
     * @param interval     pause between two sweeps
     * @param initialDelay wait after start-up before the first sweep
     * @param batch        most cases one sweep takes
     * @param grace        time an approval is left to its own first send before the sweeper may take it
     * @param maxAttempts  failed sends after which the case is stalled and the event is published
     * @param backoffBase  wait after the first failure; it doubles after each further failure
     * @param backoffMax   longest wait between two attempts
     */
    @Validated
    @ConfigurationProperties("payments.recall.send-retry")
    public record RecallSend(@DefaultValue("true") boolean enabled, @NotNull @DefaultValue("PT30S") Duration interval,
                             @NotNull @DefaultValue("PT30S") Duration initialDelay, @Min(1) @Max(200) @DefaultValue("50") int batch,
                             @NotNull @DefaultValue("PT15S") Duration grace, @Min(1) @Max(50) @DefaultValue("6") int maxAttempts,
                             @NotNull @DefaultValue("PT1M") Duration backoffBase, @NotNull @DefaultValue("PT30M") Duration backoffMax) {

        /** Wait before the next attempt after {@code failures} failed ones (1 for the first), capped at {@code backoffMax}. */
        public Duration backoff(int failures) {
            long shifts = Math.max(0, Math.min(failures - 1, 20));
            Duration d = backoffBase.multipliedBy(1L << shifts);
            return d.compareTo(backoffMax) > 0 ? backoffMax : d;
        }
    }

    /**
     * Activity (D-116).
     *
     * @param pageSize       entries on the first page (default 20)
     * @param maxPageSize    most entries one call may ask for
     * @param lookbackMonths how far back the customer can go (default 12); older entries stay on statements
     * @param inProgress     most in-progress orders shown above the first page
     */
    @Validated
    @ConfigurationProperties("payments.activity")
    public record Activity(@Min(1) @Max(100) @DefaultValue("20") int pageSize, @Min(1) @Max(100) @DefaultValue("50") int maxPageSize,
                           @Min(1) @Max(60) @DefaultValue("12") int lookbackMonths, @Min(0) @Max(20) @DefaultValue("5") int inProgress) {
    }

    /**
     * Alert wording. The text a customer reads for a return reason, by the hub's canonical reason code; a code that is not listed
     * gets {@code defaultReturnText}. {@code recalledText} is used when the return answers the customer's own recall. Wording never
     * mentions scam, fraud or risk (D-105).
     */
    @Validated
    @ConfigurationProperties("payments.alerts")
    public record Alerts(Map<String, String> returnWording, @NotBlank @DefaultValue("The receiving bank sent it back.") String defaultReturnText,
                         @NotBlank @DefaultValue("You asked for it back and the receiving bank agreed.") String recalledText,
                         @NotBlank @DefaultValue("Money received") String creditTitle,
                         @NotBlank @DefaultValue("It came back") String returnTitle,
                         @Min(1) @Max(100) @DefaultValue("20") int pageSize) {

        public Alerts {
            if (returnWording == null || returnWording.isEmpty()) {
                Map<String, String> m = new LinkedHashMap<>();
                m.put("CREDITOR_ACCOUNT_CLOSED", "The account could not receive it.");
                m.put("CREDITOR_ACCOUNT_INVALID", "The account could not receive it.");
                m.put("CREDITOR_ACCOUNT_BLOCKED", "The account could not receive it.");
                returnWording = Map.copyOf(m);
            } else {
                returnWording = Map.copyOf(returnWording);
            }
        }

        public List<String> knownReturnCodes() {
            return List.copyOf(returnWording.keySet());
        }
    }
}
