package com.horus.bap.paymenthubacl.application.port.out;

import com.horus.bap.paymenthubacl.domain.model.HubCapabilities;
import com.horus.bap.paymenthubacl.domain.model.HubStatus;
import com.horus.bap.paymenthubacl.domain.model.PaymentInstruction;
import com.horus.bap.paymenthubacl.domain.model.RecallView;
import com.horus.bap.paymenthubacl.domain.model.ServiceLevel;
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

    record HubOrderStatus(String hubReference, HubStatus status, String isoReasonCode, Long hubSequence, Instant statusAt) {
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

    record ProxyResolved(String lookupId, String maskedName, String bankCode, Instant expiresAt) implements ProxyOutcome {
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
