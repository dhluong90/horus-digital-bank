package com.horus.bap.paymentsbff.application.port.out;

import com.horus.bap.paymentsbff.domain.model.PingReply;

/** One call to a service one layer below. Implemented by an adapter.out package per downstream. */
public interface DownstreamPingPort {

    PingReply ping();
}
