package com.horus.bap.payments.application.port.out;

/** The recall request to the payment hub, through {@code payment-hub-acl}. Called outside any transaction. */
public interface HubRecalls {

    record Request(String endToEndId, String recallKey, String isoReason, String caseReference, String additionalInformation) {
    }

    sealed interface Outcome permits Sent, Refused, Unavailable, NoAnswer {
    }

    /** {@code 202}: the hub has the request. */
    record Sent(String hubRecallId) implements Outcome {
    }

    /** {@code 422}: the hub will not take it ({@code RECALL_NOT_ALLOWED}, {@code RECALL_ALREADY_OPEN}); final for this case. */
    record Refused(String code) implements Outcome {
    }

    /** {@code 503}, {@code 504} or no answer: the same call, with the same key, may be repeated. */
    record Unavailable(String detail) implements Outcome {
    }

    /** The hub did not answer in time, or the connection failed: the same call, with the same key, may be repeated. */
    record NoAnswer(String detail) implements Outcome {
    }

    Outcome request(String tenantId, Request request);
}
