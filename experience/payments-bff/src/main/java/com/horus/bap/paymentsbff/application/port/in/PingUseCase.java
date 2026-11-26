package com.horus.bap.paymentsbff.application.port.in;

import com.horus.bap.paymentsbff.domain.model.PingReply;

public interface PingUseCase {

    PingReply ping();
}
