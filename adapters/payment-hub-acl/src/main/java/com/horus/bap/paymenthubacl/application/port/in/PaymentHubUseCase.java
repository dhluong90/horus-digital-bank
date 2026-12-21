package com.horus.bap.paymenthubacl.application.port.in;

import com.horus.bap.paymenthubacl.application.port.out.PaymentHubBackend.Availability;
import com.horus.bap.paymenthubacl.application.port.out.PaymentHubBackend.FxQuote;
import com.horus.bap.paymenthubacl.application.port.out.PaymentHubBackend.FxQuoteQuery;
import com.horus.bap.paymenthubacl.application.port.out.PaymentHubBackend.ProxyQuery;
import com.horus.bap.paymenthubacl.application.port.out.PaymentHubBackend.ProxyRegistration;
import com.horus.bap.paymenthubacl.application.port.out.PaymentHubBackend.ProxyRegistrationRequest;
import com.horus.bap.paymenthubacl.application.port.out.PaymentHubBackend.ProxyResolved;
import com.horus.bap.paymenthubacl.application.port.out.PaymentHubBackend.RecallRequest;
import com.horus.bap.paymenthubacl.domain.model.HubStatus;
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
