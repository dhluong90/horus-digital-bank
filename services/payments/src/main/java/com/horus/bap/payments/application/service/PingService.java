package com.horus.bap.payments.application.service;

import com.horus.bap.payments.application.port.in.PingUseCase;
import com.horus.bap.payments.application.port.out.DownstreamPingPort;
import com.horus.bap.payments.domain.model.PingReply;
import java.util.List;

public class PingService implements PingUseCase {

    static final String SERVICE = "payments";

    private final List<DownstreamPingPort> downstreams;

    public PingService(List<DownstreamPingPort> downstreams) {
        this.downstreams = List.copyOf(downstreams);
    }

    @Override
    public PingReply ping() {
        return new PingReply(SERVICE, downstreams.stream().map(DownstreamPingPort::ping).toList());
    }
}
