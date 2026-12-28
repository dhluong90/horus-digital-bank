package com.horus.bap.paymentprocess.application.port.in;

/** What became of a request key the customer's app sent to start a payment. */
public interface RequestKeyReads {

    /** The operation under which the start of a payment keeps its request key; the customer is appended. */
    String START_OPERATION = "startPayment:";

    /** STARTED: a payment was made under the key. IN_PROGRESS: the first request is still running. NONE: the key was never used. */
    enum State { STARTED, IN_PROGRESS, NONE }

    /** {@code paymentId} is set only when the state is STARTED. */
    record Answer(State state, String paymentId) {
    }

    /** Only the key of this tenant and this customer is looked at; another customer's key is NONE. */
    Answer read(String tenantId, String customerId, String requestKey);
}
