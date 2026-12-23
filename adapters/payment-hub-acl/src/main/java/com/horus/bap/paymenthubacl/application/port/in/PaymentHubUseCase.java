package com.horus.bap.paymenthubacl.application.port.in;

import com.horus.bap.paymenthubacl.application.port.out.PaymentHubBackend.Availability;
import com.horus.bap.paymenthubacl.application.port.out.PaymentHubBackend.FxQuote;
import com.horus.bap.paymenthubacl.application.port.out.PaymentHubBackend.FxQuoteQuery;
import com.horus.bap.paymenthubacl.application.port.out.PaymentHubBackend.ProxyQuery;
import com.horus.bap.paymenthubacl.application.port.out.PaymentHubBackend.ProxyRegistration;
import com.horus.bap.paymenthubacl.application.port.out.PaymentHubBackend.ProxyRegistrationRequest;
import com.horus.bap.paymenthubacl.application.port.out.PaymentHubBackend.ProxyResolved;
import com.horus.bap.paymenthubacl.application.port.out.PaymentHubBackend.RecallRequest;
import com.horus.bap.commons.money.Money;
import com.horus.bap.paymenthubacl.domain.model.HubStatus;
import com.horus.bap.paymenthubacl.domain.model.Mandate;
import com.horus.bap.paymenthubacl.domain.model.PaymentInstruction;
import com.horus.bap.paymenthubacl.domain.model.RecallView;
import com.horus.bap.paymenthubacl.domain.model.TrackingStep;
import java.time.Instant;
import java.util.List;

/** The {@code /hub/v1} operations. The tenant always comes from the caller's token. */
public interface PaymentHubUseCase {

    SubmitAnswer submit(String tenantId, String idempotencyKey, PaymentInstruction instruction, String correlationId);

    OrderStatus status(String tenantId, String endToEndId);

    /** A firm FX quote (#352): a query that changes nothing a customer can see. */
    FxQuote requestFxQuote(String tenantId, FxQuoteQuery query);

    RecallAnswerView requestRecall(String tenantId, String idempotencyKey, String endToEndId, RecallRequest request);

    RecallView recall(String tenantId, String endToEndId, String recallId);

    ProxyResolved lookupProxy(String tenantId, ProxyQuery query);

    List<Availability> availability(String tenantId);

    RegistrationAnswer registerProxy(String tenantId, String idempotencyKey, ProxyRegistrationRequest request);

    List<ProxyRegistration> proxyRegistrations(String tenantId, String customerId);

    RemovalAnswer removeProxy(String tenantId, String idempotencyKey, String registrationId, String customerId);

    List<Mandate> mandates(String tenantId, String customerId, Mandate.Status status);

    /** @throws com.horus.bap.commons.web.ProblemException 404 MANDATE_NOT_FOUND for an unknown mandate and for another customer's */
    Mandate mandate(String tenantId, String customerId, String mandateId);

    /** Each write: 200 with the mandate, or a Problem 404, 409 MANDATE_STATE_CONFLICT or 422 (expired request, limit above the request). */
    MandateAnswer approveMandate(String tenantId, String idempotencyKey, String mandateId, String customerId, Money perDebitLimit);

    MandateAnswer setMandateLimit(String tenantId, String idempotencyKey, String mandateId, String customerId, Money perDebitLimit,
                                  boolean stepUpProved);

    /**
     * The bank froze, restricted, restored or closed a debit account: its ACTIVE mandates are suspended, resumed (only those this
     * call suspended) or cancelled. All or nothing; a call older than one already applied for the account is 409 ACCOUNT_STATE_STALE.
     */
    AccountStateAnswer applyAccountState(String tenantId, String idempotencyKey, String accountId, String accountState, Long stateVersion);

    /** The mandates the call changed; replayed when the key was seen. */
    record AccountStateAnswer(List<String> mandateIds, boolean replayed) {
    }

    MandateAnswer rejectMandate(String tenantId, String idempotencyKey, String mandateId, String customerId);

    MandateAnswer cancelMandate(String tenantId, String idempotencyKey, String mandateId, String customerId);

    /** Polls the hub for open orders when the backend does not push statuses. Returns the number of new statuses. */
    int pollOpenOrders();

    /**
     * The hub's acknowledgement, the {@code 202} body. {@code holdConsumedByHub} is set only when the submission named a
     * channel hold: true when the hub consumes it, false when the caller must release it once the hub accepts (6a).
     */
    record SubmitAck(String paymentId, String endToEndId, String uetr, String hubReference, HubStatus ackStatus,
                     Instant acknowledgedAt, Boolean holdConsumedByHub) {
    }

    /** A {@code 422} refusal with the canonical reason. */
    record HubRefusal(String code, String title, String detail, String reasonCode, String isoReasonCode, String hubReference) {
    }

    /** Exactly one of {@code ack} and {@code refusal} is set; {@code status} is 202 or 422. */
    record SubmitAnswer(int status, SubmitAck ack, HubRefusal refusal, boolean replayed) {
    }

    /** {@code status} is 201 with {@code registration}, or 422 with {@code refusal}. */
    record RegistrationAnswer(int status, ProxyRegistration registration, HubRefusal refusal, boolean replayed) {
    }

    /** {@code status} is 204, or 422 with {@code refusal}. */
    record RemovalAnswer(int status, HubRefusal refusal, boolean replayed) {
    }

    /** A mandate write that succeeded ({@code 200}); a refusal is a Problem thrown to the caller. */
    record MandateAnswer(int status, Mandate mandate, boolean replayed) {
    }

    record RecallAnswerView(int status, RecallView recall, HubRefusal refusal, boolean replayed) {
    }

    /**
     * The answer of {@code GET /hub/v1/payment-orders/{endToEndId}}. {@code holdConsumedByHub} is set only when the
     * submission named a channel hold and the hub has the order (#277), so the caller knows whether to release the hold.
     */
    record OrderStatus(String paymentId, String endToEndId, String uetr, String hubReference, HubStatus hubStatus,
                       boolean finalStatus, boolean submissionSeen, String reasonCode, String isoReasonCode,
                       Instant validUntil, Instant statusAt, Long hubSequence, Boolean holdConsumedByHub,
                       TrackingStep lastTrackingStep) {

        public OrderStatus(String paymentId, String endToEndId, String uetr, String hubReference, HubStatus hubStatus,
                           boolean finalStatus, boolean submissionSeen, String reasonCode, String isoReasonCode,
                           Instant validUntil, Instant statusAt, Long hubSequence, Boolean holdConsumedByHub) {
            this(paymentId, endToEndId, uetr, hubReference, hubStatus, finalStatus, submissionSeen, reasonCode, isoReasonCode,
                    validUntil, statusAt, hubSequence, holdConsumedByHub, null);
        }
    }
}
