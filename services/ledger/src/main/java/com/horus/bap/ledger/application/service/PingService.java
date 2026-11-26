package com.horus.bap.ledger.application.service;

import com.horus.bap.ledger.application.port.in.PingUseCase;
import com.horus.bap.ledger.application.port.out.DownstreamPingPort;
import com.horus.bap.ledger.domain.model.PingReply;
import java.util.List;

public class PingService implements PingUseCase {

    static final String SERVICE = "ledger";

    private final List<DownstreamPingPort> downstreams;

    public PingService(List<DownstreamPingPort> downstreams) {
        this.downstreams = List.copyOf(downstreams);
    }

    @Override
    public PingReply ping() {
        return new PingReply(SERVICE, downstreams.stream().map(DownstreamPingPort::ping).toList());
    }
}
