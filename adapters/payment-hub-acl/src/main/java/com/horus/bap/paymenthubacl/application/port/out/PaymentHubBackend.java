package com.horus.bap.paymenthubacl.application.port.out;

import com.horus.bap.commons.money.Money;
import com.horus.bap.paymenthubacl.domain.model.HubCapabilities;
import com.horus.bap.commons.money.Money;
import com.horus.bap.paymenthubacl.domain.model.HubStatus;
import com.horus.bap.paymenthubacl.domain.model.Mandate;
import com.horus.bap.paymenthubacl.domain.model.PaymentInstruction;
import com.horus.bap.paymenthubacl.domain.model.RecallView;
import com.horus.bap.paymenthubacl.domain.model.ServiceLevel;
import com.horus.bap.paymenthubacl.domain.model.TrackingStep;
import java.time.Instant;
import java.time.LocalDate;
import java.util.List;
import java.util.Optional;

/**
 * One backend of {@code payment-hub-acl}: the bank's hub seen through the HORUS contract (D-079). The backend maps the
 * canonical model to its hub and back; it never decides retries. A backend that pushes statuses delivers them to
 * {@link com.horus.bap.paymenthubacl.application.port.in.HubInbound}. Every call may throw {@link HubUnavailable}
 * (nothing reached the hub) or {@link HubTimeout} (the outcome is not known).
 */
public interface PaymentHubBackend {

    /** Capabilities may differ per tenant: each tenant is one bank with its own hub. */
    HubCapabilities capabilities(String tenantId);

    SubmitOutcome submit(String tenantId, PaymentInstruction instruction);

    /** The hub's status of record for our end-to-end id, or empty when the hub does not know the order. */
    Optional<HubOrderStatus> status(String tenantId, String endToEndId);

    RecallOutcome requestRecall(String tenantId, String endToEndId, String recallId, RecallRequest request);

    Optional<RecallView> recall(String tenantId, String endToEndId, String recallId);

    ProxyOutcome lookupProxy(String tenantId, ProxyQuery query);

    List<Availability> availability(String tenantId);

    /** Links a customer's proxy to one of their accounts at this bank in the scheme's directory. */
    RegistrationOutcome registerProxy(String tenantId, ProxyRegistrationRequest request);

    /** The customer's active registrations at this bank. */
    List<ProxyRegistration> proxyRegistrations(String tenantId, String customerId);

    /** Unlinks a registration; only the customer who made it may. */
    RemovalOutcome removeProxy(String tenantId, String registrationId, String customerId);

    /** The customer's mandates, newest request first, at most 50; {@code status} narrows them, null means every status. */
    List<Mandate> mandates(String tenantId, String customerId, Mandate.Status status);

    /** One mandate; empty when it is unknown, of another tenant or of another customer (a read never says which). */
    Optional<Mandate> mandate(String tenantId, String customerId, String mandateId);

    /** The customer approves a request with a per-debit limit. */
    MandateOutcome approveMandate(String tenantId, String customerId, String mandateId, Money perDebitLimit);

    /** The customer changes the limit of an active mandate. */
    MandateOutcome setMandateLimit(String tenantId, String customerId, String mandateId, Money perDebitLimit, boolean stepUpProved);

    /** Max mandates one account-state call may change; above it nothing changes. */
    int MAX_ACCOUNT_STATE_MANDATES = 50;

    AccountStateOutcome applyAccountState(String tenantId, String accountId, String accountState, Long stateVersion);

    /** The customer declines a pending request. */
    MandateOutcome rejectMandate(String tenantId, String customerId, String mandateId);

    /** The customer cancels an active mandate. */
    MandateOutcome cancelMandate(String tenantId, String customerId, String mandateId);

    /**
     * A firm FX quote (#352). A backend whose hub gives none keeps this default and answers {@link FxNotSupported}; the
     * ACL then answers {@code 422 CAPABILITY_NOT_SUPPORTED}.
     */
    default FxQuoteOutcome requestFxQuote(String tenantId, FxQuoteQuery query) {
        return new FxNotSupported();
    }

    /**
     * The hub's orders for one business date and service level (null means every level), for the daily order report (#351).
     * A hub with no report keeps this default and answers empty; the ACL then answers {@code 422 CAPABILITY_NOT_SUPPORTED}.
     */
    default Optional<OrderReportData> orderReport(String tenantId, LocalDate businessDate, ServiceLevel serviceLevel) {
        return Optional.empty();
    }

    /** The answer to a submission. */
    sealed interface SubmitOutcome {
    }

    /** The hub acknowledged the order with ACTC, ACCP or PDNG. */
    record Acknowledged(String hubReference, HubStatus ackStatus, Instant acknowledgedAt) implements SubmitOutcome {
    }

    /** The hub refused the order; the ISO 20022 code says why. */
    record Rejected(String isoReasonCode, String hubReference) implements SubmitOutcome {
    }

    /** Nothing reached the hub. */
    record Unavailable() implements SubmitOutcome {
    }

    /** No answer in time; the hub may or may not hold the order. */
    record TimedOut() implements SubmitOutcome {
    }

    /** {@code lastTracking} is the last tracking step of an overseas order, or null (#353). */
    record HubOrderStatus(String hubReference, HubStatus status, String isoReasonCode, Long hubSequence, Instant statusAt,
                          TrackingStep lastTracking) {

        public HubOrderStatus(String hubReference, HubStatus status, String isoReasonCode, Long hubSequence, Instant statusAt) {
            this(hubReference, status, isoReasonCode, hubSequence, statusAt, null);
        }
    }

    /**
     * The hub refused the order on its quote: {@code FX_QUOTE_REQUIRED} (an overseas order names none), {@code FX_QUOTE_UNKNOWN},
     * {@code FX_QUOTE_EXPIRED}, {@code FX_QUOTE_USED} (already consumed by another order), {@code FX_QUOTE_MISMATCH}
     * (tenant, customer, debit account, amount or service level differ) or {@code CORRIDOR_CAP_EXCEEDED} (D-132, checked again).
     */
    record FxQuoteRefused(String code) implements SubmitOutcome {
    }

    /** What the customer is to receive, the currency of the account to debit, and the customer and account the quote is bound to. */
    record FxQuoteQuery(ServiceLevel serviceLevel, Money amount, String debitCurrency, String customerId, String debtorAccountId) {
    }

    /** One fee option: {@code chargeBearer} OUR, SHA or BEN; {@code total} is the debit for it. */
    record FxFeeOption(String chargeBearer, Money fee, Money total, boolean estimate) {
    }

    /** The rate as the bank shows it: one unit of {@code baseCurrency} is {@code value} units of {@code quoteCurrency} (D-138). */
    record FxDisplayRate(String baseCurrency, String quoteCurrency, String value) {
    }

    record FxQuote(String quoteId, ServiceLevel serviceLevel, Money amount, String fromCurrency, String toCurrency, String rate,
                   Money convertedAmount, FxDisplayRate displayRate, List<FxFeeOption> feeOptions, Instant quotedAt,
                   Instant expiresAt) {
    }

    sealed interface FxQuoteOutcome {
    }

    record FxQuoted(FxQuote quote) implements FxQuoteOutcome {
    }

    /** The hub quotes no rate for the pair, or has no fee table for the service level. */
    record FxPairNotSupported() implements FxQuoteOutcome {
    }

    /** The amount is over the corridor's cap at the hub (D-132). */
    record FxCorridorCapExceeded() implements FxQuoteOutcome {
    }

    /** The hub gives no firm quote at all. */
    record FxNotSupported() implements FxQuoteOutcome {
    }

    /** One order of the hub's report. {@code settlementCycle} is null while the order is not in a cycle. */
    record ReportedOrder(String endToEndId, String uetr, String hubReference, HubStatus status, String isoReasonCode, Money amount,
                         ServiceLevel serviceLevel, String settlementCycle, Instant statusAt) {
    }

    /** The hub's whole report for the day; {@code hubBusinessDate} is today on the hub's clock; {@code closed} says
     * the day's orders are complete, not that the report is final (a return can still follow); {@code windowStart} and {@code cutOffAt}
     * bound the business date on the hub's clock. */
    record OrderReportData(List<ReportedOrder> orders, LocalDate hubBusinessDate, boolean closed, Instant generatedAt,
                           Instant windowStart, Instant cutOffAt) {
    }

    record RecallRequest(String reason, String caseReference, Instant customerDeclarationAt, String additionalInformation) {
    }

    sealed interface RecallOutcome {
    }

    record RecallRequested(RecallView recall) implements RecallOutcome {
    }

    /** The order is not settled, so it cannot be recalled. */
    record RecallNotAllowed() implements RecallOutcome {
    }

    record RecallAlreadyOpen() implements RecallOutcome {
    }

    record OrderUnknown() implements RecallOutcome {
    }

    record ProxyQuery(String proxyType, String proxyValue, String destinationCountry) {
    }

    sealed interface ProxyOutcome {
    }

    /** {@code registeredName} is the scheme's registered account name, for the bank's server side only; null when none. */
    record ProxyResolved(String lookupId, String maskedName, String bankCode, Instant expiresAt, String registeredName)
            implements ProxyOutcome {
        public ProxyResolved(String lookupId, String maskedName, String bankCode, Instant expiresAt) {
            this(lookupId, maskedName, bankCode, expiresAt, null);
        }

        @Override
        public String toString() {
            return "ProxyResolved[lookupId=" + lookupId + ", bankCode=" + bankCode + ", expiresAt=" + expiresAt + "]";
        }
    }

    record ProxyNotFound() implements ProxyOutcome {
    }

    record ProxyRateLimited() implements ProxyOutcome {
    }

    /** {@code proxyType} is MOBILE, NRIC or UEN; {@code customerId} is the bank's party id of the customer. */
    record ProxyRegistrationRequest(String proxyType, String proxyValue, String customerId, String accountId,
                                    String accountHolderName) {
    }

    record ProxyRegistration(String registrationId, String proxyType, String proxyValue, String customerId, String accountId,
                             String maskedName, Instant registeredAt) {
    }

    sealed interface RegistrationOutcome {
    }

    record Registered(ProxyRegistration registration) implements RegistrationOutcome {
    }

    /** The proxy is already linked at this bank. */
    record AlreadyRegistered() implements RegistrationOutcome {
    }

    /** The proxy is linked at another participant of the scheme. */
    record RegisteredAtOtherBank() implements RegistrationOutcome {
    }

    sealed interface RemovalOutcome {
    }

    record Removed() implements RemovalOutcome {
    }

    record RegistrationNotFound() implements RemovalOutcome {
    }

    /** The registration belongs to another customer. */
    record NotOwned() implements RemovalOutcome {
    }

    /** What a mandate call did. A repeat of an action already done is {@link MandateDone} with no change. */
    sealed interface MandateOutcome {
    }

    record MandateDone(Mandate mandate) implements MandateOutcome {
    }

    record MandateUnknown() implements MandateOutcome {
    }

    /** The limit is higher than the one in force and the call carries no step-up reference (hub contract 1.2). */
    record MandateStepUpRequired() implements MandateOutcome {
    }

    sealed interface AccountStateOutcome {
    }

    record AccountStateApplied(List<String> mandateIds) implements AccountStateOutcome {
    }

    /** A later state of this account was already applied. */
    record AccountStateStale() implements AccountStateOutcome {
    }

    /** More mandates would change than one call may change; nothing changed. */
    record AccountStateTooMany() implements AccountStateOutcome {
    }

    /** The action does not fit the mandate's state, for example cancelling a request nobody approved. */
    record MandateStateConflict(Mandate.Status status) implements MandateOutcome {
    }

    /** The request was not answered by the organisation's own expiry. */
    record MandateRequestLapsed() implements MandateOutcome {
    }

    /** The limit is above what the organisation asked, not positive, or in another currency (D-112). */
    record MandateLimitInvalid() implements MandateOutcome {
    }

    /** State is OPEN, STAND_IN, QUEUING or CLOSED. */
    record Availability(ServiceLevel serviceLevel, String state, boolean acceptsSubmissions, LocalDate businessDate,
                        Instant nextOpenAt) {
    }

    /** Nothing reached the hub. */
    final class HubUnavailable extends RuntimeException {
        public HubUnavailable(String message) {
            super(message);
        }
    }

    /** The hub did not answer in time. */
    final class HubTimeout extends RuntimeException {
        public HubTimeout(String message) {
            super(message);
        }
    }
}
