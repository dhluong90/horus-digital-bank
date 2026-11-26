package @PKG@.application.port.out;

import @PKG@.domain.model.PingReply;

/** One call to a service one layer below. Implemented by an adapter.out package per downstream. */
public interface DownstreamPingPort {

    PingReply ping();
}
