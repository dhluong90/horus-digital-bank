package @PKG@.application.service;

import @PKG@.application.port.in.PingUseCase;
import @PKG@.application.port.out.DownstreamPingPort;
import @PKG@.domain.model.PingReply;
import java.util.List;

public class PingService implements PingUseCase {

    static final String SERVICE = "@NAME@";

    private final List<DownstreamPingPort> downstreams;

    public PingService(List<DownstreamPingPort> downstreams) {
        this.downstreams = List.copyOf(downstreams);
    }

    @Override
    public PingReply ping() {
        return new PingReply(SERVICE, downstreams.stream().map(DownstreamPingPort::ping).toList());
    }
}
