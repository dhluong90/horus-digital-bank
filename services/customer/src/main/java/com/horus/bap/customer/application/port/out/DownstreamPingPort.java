package com.horus.bap.customer.application.port.out;

import com.horus.bap.customer.domain.model.PingReply;

/** One call to a service one layer below. Implemented by an adapter.out package per downstream. */
public interface DownstreamPingPort {

    PingReply ping();
}
