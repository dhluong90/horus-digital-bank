package com.horus.bap.paymenthubacl.application.port.in;

import com.horus.bap.commons.money.Money;
import java.time.Duration;
import java.time.Instant;
import java.time.LocalDate;
import java.util.List;
import java.util.Set;

/**
 * The control API of the {@code simulated} hub backend: tests and demos script hub behaviour per end-to-end id or per
 * time window. It exists only when the backend is {@code simulated} and the control switch is on; no bank profile
 * turns it on.
 */
public interface HubSimulatorControl {

    /** Scripts what the hub does with the next submission of this end-to-end id. */
    void script(String tenantId, Script script);

    /**
     * Opens an end-of-day window: availability answers {@code state}, and orders submitted in it are held pending until
     * it closes. {@code pendingAs} says how the hub shows {@code PDNG}: ACK (the acknowledgement is PDNG), EVENT (ACTC,
     * then a pushed PDNG) or QUERY (ACTC, then PDNG only in the status query answer).
     */
    void openWindow(String tenantId, String state, Set<String> serviceLevels, Duration duration, String pendingAs);

    /** Closes the window now and releases the held orders. Returns how many were released. */
    int closeWindow(String tenantId);

    /**
     * Sets the hub's capabilities; a null leaves one unchanged. Poll-only ({@code statusPush=false}), "does not honour
     * {@code validUntil}", "cannot consume hold".
     */
    void mode(String tenantId, Boolean statusPush, Boolean honoursValidUntil, Boolean consumesHold);

    /**
     * Makes every proxy lookup of the tenant fail the same way until changed: {@code TIMEOUT} (the hub does not answer in time),
     * {@code UNAVAILABLE} (the hub cannot be reached) or {@code RATE_LIMITED} (the hub's own lookup limit); {@code NONE}
     * restores normal answers. Submissions are not affected. {@link #reset} also clears it.
     */
    void lookupFault(String tenantId, String fault);

    /** The hub's current capabilities and window, for the demo script. */
    String describe(String tenantId);

    /**
     * Changes the name (and, when {@code bankCode} is set, the bank) of a directory entry, or adds an entry, which then
     * needs {@code bankCode}. A changed name makes the next lookup disagree with an earlier one.
     *
     * @return true when the entry was added
     */
    boolean setProxy(String tenantId, String proxyType, String proxyValue, String maskedName, String bankCode, String registeredName);

    default boolean setProxy(String tenantId, String proxyType, String proxyValue, String maskedName, String bankCode) {
        return setProxy(tenantId, proxyType, proxyValue, maskedName, bankCode, null);
    }

    /**
     * Announces a credit into one of the bank's accounts, as the hub does for an incoming PayNow or FAST payment (camt.054): one
     * {@code payment-hub.credit.received.v1} event. With the core link on, the account is credited in the core first, once, keyed
     * by the hub reference. The same {@code hubMessageId} sent twice is one event and one booking.
     *
     * @return the hub message id used
     */
    String creditAccount(String tenantId, Credit credit);

    /**
     * A biller asks a customer of the test bank for a direct debit (eDDA, #313): the mandate is PENDING_APPROVAL and one
     * {@code payment-hub.mandate.requested.v1} event follows. The request lapses to EXPIRED at the lesser of {@code ttl} (the
     * organisation's own expiry; the tenant's default when null) and the bank's maximum for the tenant.
     *
     * @return the mandate id
     */
    String raiseMandateRequest(String tenantId, MandateRequest request);

    /** The biller ends an active mandate. @throws com.horus.bap.commons.web.ProblemException 404 when unknown, 409 when not ACTIVE */
    void cancelMandateAsBiller(String tenantId, String mandateId);

    /** A biller collects an amount under a mandate; the hub decides, advises once per debit id and answers the same again. */
    DebitResult raiseDebit(String tenantId, String mandateId, com.horus.bap.commons.money.Money amount, String debitId);

    /**
     * Puts an order in the hub's log that the ACL never forwarded (#351), for the reconciliation demo: it appears in the daily
     * order report with {@code submissionSeen: false}.
     *
     * @return the order's hub reference
     * @throws com.horus.bap.commons.web.ProblemException {@code 400} when the hub already holds the end-to-end id
     */
    String injectOrder(String tenantId, InjectedOrder order);

    /**
     * Moves the hub's clock forward by {@code by} (1 second to 31 days), and the linked core's clock with it (#353), then runs,
     * in order of their due time, the scheduled steps that are now due. The clock is the service's, not the tenant's.
     *
     * @throws com.horus.bap.commons.web.ProblemException {@code 503} when the linked core cannot be reached (nothing moved),
     *         {@code 409} when this deployment's clock cannot be moved
     */
    ClockMove advanceClock(String tenantId, Duration by);

    /** Forgets every order, script and window of the tenant, restores the default mode and the seeded proxy directory. */
    void reset(String tenantId);

    /**
     * @param ttl the organisation's own expiry of the request, or null for the tenant's default
     */
    record MandateRequest(String customerId, String accountId, String billerId, String billerName, String billerReference,
                          com.horus.bap.commons.money.Money requestedLimit, Duration ttl) {
    }

    /** @param outcome ACCEPTED or REFUSED; the reason codes are set only for a refusal */
    record DebitResult(String debitId, String outcome, String reasonCode, String isoReasonCode) {
    }

    /**
     * @param endToEndId      the end-to-end id the order is held under; the hub must not hold it already
     * @param amount          the order's amount
     * @param hubStatus       ACTC, ACCP, PDNG, ACSP, ACSC or RJCT; ACSC when null
     * @param serviceLevel    the service level; INSTANT when null
     * @param businessDate    the hub's business date of the order; today on the hub's clock when null
     * @param settlementCycle the cycle the report shows; the cycle of the order's status time when null
     */
    record InjectedOrder(String endToEndId, Money amount, String hubStatus, String serviceLevel, LocalDate businessDate,
                         String settlementCycle) {
    }

    /** The clock after a move, the hub's business date at that time, and how many scheduled steps ran because of it. */
    record ClockMove(Instant now, LocalDate businessDate, int stepsRun) {
    }

    /**
     * @param hubMessageId  the hub's message id; generated when null. The same id again is a duplicate the ACL ignores
     * @param accountId     the account credited, as the bank's core knows it
     * @param amount        what arrived
     * @param counterpartyNameMasked the sender's name, already masked, or null
     * @param serviceLevel  INSTANT, GIRO, HIGH_VALUE, XB_PAYNOW or SWIFT, or null
     */
    record Credit(String hubMessageId, String accountId, com.horus.bap.commons.money.Money amount, String counterpartyNameMasked,
                  String serviceLevel) {
    }

    /**
     * @param endToEndId   the order the script applies to
     * @param scenario     SETTLE, REJECT_AT_SUBMIT, REJECT_AFTER_ACCEPT, LATE_STATUS, LOST_STATUS, DUPLICATE_STATUS,
     *                     OUT_OF_ORDER, TIMEOUT_RECEIVED, NOT_RECEIVED, LANDS_LATE (a timed-out submission that reaches the hub after
     *                     {@code delay}; dropped there if the hub honours validUntil and it has passed), UNAVAILABLE,
     *                     RETURN_AFTER_SETTLEMENT
     * @param isoReasonCode for rejects, returns and rejected recalls; the scenario default when null
     * @param delay        for LATE_STATUS, how long the final status waits; for returns, the wait after settlement
     * @param sequence     the statuses pushed after the acknowledgement (or after a window releases the order), in
     *                     order; replaces the scenario's own steps; for OUT_OF_ORDER the default is ACCP, ACSC, ACSP
     * @param recallAnswer ACCEPTED (default) or REJECTED, the answer to a recall request on this order
     */
    record Script(String endToEndId, String scenario, String isoReasonCode, Duration delay, List<String> sequence,
                  String recallAnswer) {
    }
}
