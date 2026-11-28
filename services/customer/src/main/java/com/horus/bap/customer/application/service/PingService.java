package com.horus.bap.customer.application.service;

import com.horus.bap.customer.application.port.in.PingUseCase;
import com.horus.bap.customer.application.port.out.DownstreamPingPort;
import com.horus.bap.customer.domain.model.PingReply;
import java.util.List;

public class PingService implements PingUseCase {

    static final String SERVICE = "customer";

    private final List<DownstreamPingPort> downstreams;

    public PingService(List<DownstreamPingPort> downstreams) {
        this.downstreams = List.copyOf(downstreams);
    }

    @Override
    public PingReply ping() {
        return new PingReply(SERVICE, downstreams.stream().map(DownstreamPingPort::ping).toList());
    }
}
