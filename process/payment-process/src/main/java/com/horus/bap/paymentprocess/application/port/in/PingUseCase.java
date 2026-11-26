package com.horus.bap.paymentprocess.application.port.in;

import com.horus.bap.paymentprocess.domain.model.PingReply;

public interface PingUseCase {

    PingReply ping();
}
