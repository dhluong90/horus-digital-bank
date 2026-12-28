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
                .map(kept -> !kept.answered() ? new Answer(State.IN_PROGRESS, null)
                        : kept.paymentId() == null ? new Answer(State.NONE, null) : new Answer(State.STARTED, kept.paymentId()))
                .orElseGet(() -> new Answer(State.NONE, null));
    }
}
