package com.horus.bap.ledger.application.port.in;

import com.horus.bap.ledger.domain.model.PingReply;

public interface PingUseCase {

    PingReply ping();
}
