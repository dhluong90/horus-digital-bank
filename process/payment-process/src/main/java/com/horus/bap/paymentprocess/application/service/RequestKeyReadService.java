package com.horus.bap.paymentprocess.application.service;

import com.horus.bap.paymentprocess.application.port.in.RequestKeyReads;
import com.horus.bap.paymentprocess.application.port.out.StartedRequests;

public class RequestKeyReadService implements RequestKeyReads {

    private final StartedRequests requests;

    public RequestKeyReadService(StartedRequests requests) {
        this.requests = requests;
    }

    @Override
    public Answer read(String tenantId, String customerId, String requestKey) {
        return requests.find(tenantId, START_OPERATION + customerId, requestKey)
                .map(kept -> {
                    if (!kept.answered()) {
                        return new Answer(State.IN_PROGRESS, null);
                    }
                    if (kept.paymentId() == null) {
                        // The key was answered but the answer names no payment: "nothing" would be the unsafe reading, so it is an error.
                        throw new IllegalStateException("the stored answer of a request key names no payment");
                    }
                    return new Answer(State.STARTED, kept.paymentId());
                })
                .orElseGet(() -> new Answer(State.NONE, null));
    }
}
