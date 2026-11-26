package com.horus.bap.paymentprocess.application.service;

import com.horus.bap.paymentprocess.application.port.in.PingUseCase;
import com.horus.bap.paymentprocess.application.port.out.DownstreamPingPort;
import com.horus.bap.paymentprocess.domain.model.PingReply;
import java.util.List;

public class PingService implements PingUseCase {

    static final String SERVICE = "payment-process";

    private final List<DownstreamPingPort> downstreams;

    public PingService(List<DownstreamPingPort> downstreams) {
        this.downstreams = List.copyOf(downstreams);
    }

    @Override
    public PingReply ping() {
        return new PingReply(SERVICE, downstreams.stream().map(DownstreamPingPort::ping).toList());
    }
}
