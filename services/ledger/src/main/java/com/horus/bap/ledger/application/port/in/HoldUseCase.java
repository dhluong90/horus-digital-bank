package com.horus.bap.ledger.application.port.in;

import com.horus.bap.commons.money.Money;
import com.horus.bap.ledger.domain.model.Hold;
import com.horus.bap.ledger.domain.model.Journal;

public interface HoldUseCase {

    record PlaceHold(String tenantId, String key, String paymentId, String accountId, Money amount, String correlationId) {
    }

    record CaptureHold(String tenantId, String key, String holdId, String creditAccountId, String correlationId) {
    }

    record ReleaseHold(String tenantId, String key, String holdId, String correlationId) {
    }

    Hold place(PlaceHold command);

    Journal capture(CaptureHold command);

    Hold release(ReleaseHold command);
}
