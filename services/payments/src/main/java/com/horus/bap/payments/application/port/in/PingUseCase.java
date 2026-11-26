package com.horus.bap.payments.application.port.in;

import com.horus.bap.payments.domain.model.PingReply;

public interface PingUseCase {

    PingReply ping();
}
