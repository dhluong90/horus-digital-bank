package com.horus.bap.payments.config;

import jakarta.validation.constraints.Max;
import jakarta.validation.constraints.Min;
import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.NotEmpty;
import jakarta.validation.constraints.NotNull;
import java.time.Duration;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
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
     * @param maxPerDay      most recall requests one customer may open in one calendar day of the bank's business zone; a case closed
     *                       later still counts, so the cap cannot be reset by rejecting one (D-139, default 3)
     * @param stepUpAction   the iam step-up action a recall request consumes when the step-up rule says so (D-139); its binding is
     *                       paymentId, currency and amountMinor of the recalled payment, rebuilt here from the stored order
     * @param reasonLabels   the words shown for each reason code, in the order the app lists them (D-113); a code of {@code reasons}
     *                       that has no label is listed last with the code as its label
     * @param blockedWording the plain words for each reason a payment cannot be recalled now, by code (no scam or risk wording, D-105)
     */
    @Validated
    @ConfigurationProperties("payments.recall")
    public record Recall(@Min(1) @Max(365) @DefaultValue("30") int windowDays, Map<String, String> allowedKinds,
                         Map<String, String> reasons, @Min(0) @Max(105) @DefaultValue("105") int maxEvidence,
                         @DefaultValue("true") boolean enabled, @NotBlank @DefaultValue("linked_customer_id") String linkedCustomerClaim,
                         @NotBlank @DefaultValue("NONE") String noLinkMarker, @Min(1) @Max(50) @DefaultValue("3") int maxPerDay,
                         @NotBlank @DefaultValue("RECALL_REQUEST") String stepUpAction, Map<String, String> reasonLabels,
                         Map<String, String> blockedWording) {

        public Recall {
            if (reasonLabels == null || reasonLabels.isEmpty()) {
                Map<String, String> m = new LinkedHashMap<>();
                m.put("MISTAKE", "I sent it by mistake");
                m.put("WRONG_AMOUNT", "I sent the wrong amount");
                m.put("OTHER", "Something else");
                reasonLabels = m;
            } else {
                reasonLabels = new LinkedHashMap<>(reasonLabels);
            }
            if (blockedWording == null || blockedWording.isEmpty()) {
                Map<String, String> m = new LinkedHashMap<>();
                m.put("RECALL_NOT_ALLOWED", "This payment cannot be asked back. Contact us if you need help.");
                m.put("RECALL_WINDOW_PASSED", "It is too late to ask for this payment back. Contact us if you need help.");
                m.put("RECALL_ALREADY_OPEN", "You have already asked for this payment back.");
                m.put("RECALL_DAILY_LIMIT_REACHED", "You have asked for the most payments back that we take in one day. Try again tomorrow.");
                blockedWording = Map.copyOf(m);
            } else {
                blockedWording = Map.copyOf(blockedWording);
            }
            allowedKinds = allowedKinds == null || allowedKinds.isEmpty()
                    ? Map.of("SG_FAST_ACCOUNT", "ACCOUNT", "SG_P2P", "PROXY") : Map.copyOf(allowedKinds);
            reasons = reasons == null || reasons.isEmpty()
                    ? Map.of("MISTAKE", "AC03", "WRONG_AMOUNT", "AM09", "OTHER", "CUST") : Map.copyOf(reasons);
        }
    }

    /**
     * Retry of an approved recall the hub has not taken (#319). A case stays APPROVED while the hub is down; the sweeper asks again
     * with the case id as key, waits longer after each failure, and once the case is {@code maxAge} old stops and publishes
     * {@code payments.recall.stuck.v1} for an operator to act on. One hub that does not answer ends the sweep (ADR-0013).
     *
     * @param enabled      runs the scheduled sweeper; off leaves only the manual send
     * @param interval     pause between two sweeps
     * @param initialDelay wait after start-up before the first sweep
     * @param batch        most cases one sweep takes
     * @param grace        time an approval is left to its own first send before the sweeper may take it
     * @param maxAge       time since approval after which a case the hub still has not taken is stalled and the event is published
     *                     (ADR-0013, default 24 hours); a case is not rejected, an operator decides
     * @param backoffBase  wait after the first failure; it doubles after each further failure
     * @param backoffMax   longest wait between two attempts; also the lease a sweep puts on the cases it took, so it must be longer
     *                     than the hub call (the hub client's connect and read timeouts together); the service refuses to start otherwise
     */
    @Validated
    @ConfigurationProperties("payments.recall.send-retry")
    public record RecallSend(@DefaultValue("true") boolean enabled, @NotNull @DefaultValue("PT30S") Duration interval,
                             @NotNull @DefaultValue("PT30S") Duration initialDelay, @Min(1) @Max(200) @DefaultValue("50") int batch,
                             @NotNull @DefaultValue("PT15S") Duration grace, @NotNull @DefaultValue("PT24H") Duration maxAge,
                             @NotNull @DefaultValue("PT1M") Duration backoffBase, @NotNull @DefaultValue("PT30M") Duration backoffMax) {

        /**
         * The lease a sweep puts on the cases it takes is {@code backoffMax}; a hub call that can outlast it would let a second
         * replica ask for the same case while the first still waits (ADR-0013). Refuses to start on such a setting.
         */
        public void requireLeaseAboveHubCall(Duration hubConnectTimeout, Duration hubReadTimeout) {
            Duration call = hubConnectTimeout.plus(hubReadTimeout);
            if (call.compareTo(backoffMax) >= 0) {
                throw new IllegalStateException("payments.recall.send-retry.backoff-max (" + backoffMax + ") must be longer than the hub call "
                        + "(connect + read timeout = " + call + "), or two replicas could ask the hub for the same recall");
            }
        }

        /** Wait before the next attempt after {@code failures} failed ones (1 for the first), capped at {@code backoffMax}. */
        public Duration backoff(int failures) {
            long shifts = Math.max(0, Math.min(failures - 1, 20));
            Duration d = backoffBase.multipliedBy(1L << shifts);
            return d.compareTo(backoffMax) > 0 ? backoffMax : d;
        }
    }

    /**
     * The step-up rule a recall request and a raise of a repeating payment follow, the same as a payment (D-122, D-139): step-up when
     * the amount of one payment is at or above the payment type's signature floor ({@code payments.v2.payment-types.*.signature-required-from}),
     * or while the customer's device is inside the new-device cooling-off (D-104). The "new payee" test does not apply to either.
     *
     * @param coolingOffEnabled    the {@code coolingOff} feature of the bank profile; off asks iam nothing about the device
     * @param coolingOffHours      hours after a device is bound in which the rule asks for step-up; the SRF floor is 12 (profile {@code newDevice.coolingOffHours})
     * @param planAmountRaiseAction the iam action a raise of a repeating payment consumes; its binding is instructionId, currency and amountMinor
     */
    @Validated
    @ConfigurationProperties("payments.step-up-rule")
    public record StepUpRule(@DefaultValue("false") boolean coolingOffEnabled,
                             @Min(value = 12, message = "below the 12 hour SRF floor") @DefaultValue("12") int coolingOffHours,
                             @NotBlank @DefaultValue("STANDING_INSTRUCTION_AMOUNT_RAISE") String planAmountRaiseAction) {
    }

    /**
     * Activity (D-116).
     *
     * @param pageSize       entries on the first page (default 20)
     * @param maxPageSize    most entries one call may ask for
     * @param lookbackMonths how far back the customer can go (default 12); older entries stay on statements
     * @param inProgress     most in-progress orders shown above the first page
     * @param notConfirmedReasons reason codes of orders that the customer cancelled or declined; every other payment that was not sent is listed
     */
    @Validated
    @ConfigurationProperties("payments.activity")
    public record Activity(@Min(1) @Max(100) @DefaultValue("20") int pageSize, @Min(1) @Max(100) @DefaultValue("50") int maxPageSize,
                           @Min(1) @Max(60) @DefaultValue("12") int lookbackMonths, @Min(0) @Max(20) @DefaultValue("5") int inProgress,
                           @NotEmpty @DefaultValue({"CANCELLED_BY_CUSTOMER", "SCHEDULE_CANCELLED", "DUPLICATE_DECLINED"})
                           Set<String> notConfirmedReasons) {
    }

    /**
     * Alert wording. The text a customer reads for a return reason, by the hub's canonical reason code; a code that is not listed
     * gets {@code defaultReturnText}. {@code recalledText} is used when the return answers the customer's own recall. Wording never
     * mentions scam, fraud or risk (D-105).
     *
     * @param planPaymentText   a payment of a repeating plan that was not made; {@code {payment}} is the amount and payee, {@code {date}} its day
     * @param planLastText      added when no payment of the plan is left
     * @param planNotSetUpText  as {@code planPaymentText}, when it was the first payment, nobody confirmed it and the plan ended with it
     * @param limitRaisedText   {@code {limit}} is a name of {@code limitNames} or {@code limitNameOther}, {@code {amount}} the new daily limit
     * @param limitNames        what the app calls the limit of a payment type
     * @param lockReleasedText  {@code {amount}} is the amount that was locked
     * @param limitRequestedText   {@code {limit}} and {@code {amount}} as in {@code limitRaisedText}
     * @param unlockRequestedText  {@code {amount}} is the amount that is locked
     * @param recallRefusedText    {@code {payment}} is the amount and payee; it gives no reason
     * @param mandateRequestedText {@code {organisation}} is the biller or {@code mandateOrganisationOther}, {@code {date}} the last day to answer
     * @param planNotConfirmedText the plan ended because nobody confirmed its first payment, and no {@code planNotSetUpText} was told
     * @param currencySigns     how the app writes a currency; one that is not listed shows its code
     */
    @Validated
    @ConfigurationProperties("payments.alerts")
    public record Alerts(Map<String, String> returnWording, @NotBlank @DefaultValue("The receiving bank sent it back.") String defaultReturnText,
                         @NotBlank @DefaultValue("You asked for it back and the receiving bank agreed.") String recalledText,
                         @NotBlank @DefaultValue("Money received") String creditTitle,
                         @NotBlank @DefaultValue("It came back") String returnTitle,
                         @NotBlank @DefaultValue("You asked for a payment back") String recallRequestedTitle,
                         @NotBlank @DefaultValue("You asked the bank to get this payment back. We will tell you what the receiving bank says.")
                         String recallRequestedText,
                         @NotBlank @DefaultValue("An update on your payment") String repairTitle,
                         @NotBlank @DefaultValue("Your payment went through. We have confirmed it with the receiving bank.") String repairSettledText,
                         @NotBlank @DefaultValue("Your payment did not go through and no money has left your account.") String repairFailedText,
                         @NotBlank @DefaultValue("Your payment was not sent and the money held for it is released.") String repairReleasedText,
                         @Min(1) @Max(100) @DefaultValue("20") int pageSize,
                         @NotBlank @DefaultValue("A direct debit was taken") String debitTakenTitle,
                         @NotBlank @DefaultValue("was taken from your account under a direct debit you set up.") String debitTakenText,
                         @NotBlank @DefaultValue("A direct debit was not taken") String debitRefusedTitle,
                         @NotBlank @DefaultValue("was asked for under a direct debit and the bank did not pay it.") String debitRefusedText,
                         @NotBlank @DefaultValue("Your direct debit has ended") String mandateEndedTitle,
                         @NotBlank @DefaultValue("Your direct debit has ended and nothing more will be taken under it.") String mandateEndedText,
                         @NotBlank @DefaultValue("We did not make a repeating payment") String planMissedTitle,
                         @NotBlank @DefaultValue("We could not send a repeating payment") String planFailedTitle,
                         @NotBlank @DefaultValue("{payment} was due on {date}. Nothing was sent. "
                                 + "If you still want to pay it, make the payment yourself.") String planPaymentText,
                         @NotBlank @DefaultValue("No more payments are left in this plan.") String planLastText,
                         @NotBlank @DefaultValue("{payment} was due on {date}. Nothing was sent. This repeating payment was not set up. "
                                 + "No later payments will be sent. If you still want to pay it, make the payment yourself.") String planNotSetUpText,
                         @NotBlank @DefaultValue("Your higher limit has started") String limitRaisedTitle,
                         @NotBlank @DefaultValue("Your {limit} went up to {amount} a day. "
                                 + "If you did not ask for this, lower it in Limits and contact us.") String limitRaisedText,
                         Map<String, String> limitNames,
                         @NotBlank @DefaultValue("daily limit") String limitNameOther,
                         @NotBlank @DefaultValue("Your locked money is available again") String lockReleasedTitle,
                         @NotBlank @DefaultValue("The lock on {amount} has ended. "
                                 + "If you did not ask for this, lock it again in Money Lock and contact us.") String lockReleasedText,
                         Map<String, String> currencySigns,
                         @NotBlank @DefaultValue("A higher limit was requested") String limitRequestedTitle,
                         @NotBlank @DefaultValue("We received a request to raise your {limit} to {amount} a day. It starts after a waiting time. "
                                 + "If this was not you, choose \"Keep my current limit\" in Limits and contact us.") String limitRequestedText,
                         @NotBlank @DefaultValue("An unlock of your money was requested") String unlockRequestedTitle,
                         @NotBlank @DefaultValue("We received a request to unlock {amount}. It unlocks after a waiting time. "
                                 + "If this was not you, choose \"Keep it locked\" in Money Lock and contact us.") String unlockRequestedText,
                         @NotBlank @DefaultValue("We could not get this payment back") String recallRefusedTitle,
                         @NotBlank @DefaultValue("{payment}. Nothing was returned. "
                                 + "Open the payment to see your request, or contact us if you need help.") String recallRefusedText,
                         @NotBlank @DefaultValue("New direct debit request") String mandateRequestedTitle,
                         @NotBlank @DefaultValue("{organisation} asks to take payments from your account. The last day to answer is {date}. "
                                 + "If you do not know them, decline it.")
                         String mandateRequestedText,
                         @NotBlank @DefaultValue("An organisation") String mandateOrganisationOther,
                         @NotBlank @DefaultValue("A repeating payment was stopped") String planStoppedTitle,
                         @NotBlank @DefaultValue("{payment} will not be sent any more. If this was not you, contact us.") String planStoppedText,
                         @NotBlank @DefaultValue("A repeating payment was skipped") String planSkippedTitle,
                         @NotBlank @DefaultValue("{payment}, due on {date}, will not be sent. If this was not you, contact us.") String planSkippedText,
                         @NotBlank @DefaultValue("{payment}, due on {date}, will not be sent. No more payments are left in this plan. "
                                 + "If this was not you, contact us.") String planSkippedLastText,
                         @NotBlank @DefaultValue("A scheduled payment was cancelled") String scheduledCancelledTitle,
                         @NotBlank @DefaultValue("{payment}, due on {date}, will not be sent. If this was not you, contact us.")
                         String scheduledCancelledText,
                         @NotBlank @DefaultValue("A repeating payment was not set up") String planNotConfirmedTitle,
                         @NotBlank @DefaultValue("{payment} was not confirmed. Nothing was sent. No later payments will be sent. "
                                 + "If you still want this plan, set it up again.") String planNotConfirmedText) {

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
            limitNames = limitNames == null || limitNames.isEmpty()
                    ? Map.of("SG_P2P", "PayNow limit", "SG_FAST", "bank transfer limit", "BILL_PAYMENT", "bills limit") : Map.copyOf(limitNames);
            currencySigns = currencySigns == null || currencySigns.isEmpty() ? Map.of("SGD", "S$") : Map.copyOf(currencySigns);
        }

        public List<String> knownReturnCodes() {
            return List.copyOf(returnWording.keySet());
        }
    }
}
