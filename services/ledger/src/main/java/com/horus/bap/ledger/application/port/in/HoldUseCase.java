package com.horus.bap.ledger.application.port.in;

import com.horus.bap.commons.money.Money;
import com.horus.bap.ledger.domain.model.Hold;
import com.horus.bap.ledger.domain.model.Journal;
import java.time.Instant;
import java.util.List;

public interface HoldUseCase {

    record PlaceHold(String tenantId, String key, String paymentId, String accountId, Money amount, Instant expiresAt,
                     String correlationId) {
        public PlaceHold(String tenantId, String key, String paymentId, String accountId, Money amount, String correlationId) {
            this(tenantId, key, paymentId, accountId, amount, null, correlationId);
        }
    }

    record CaptureHold(String tenantId, String key, String holdId, String creditAccountId, String scheme,
                       String correlationId) {
        public CaptureHold(String tenantId, String key, String holdId, String creditAccountId, String correlationId) {
            this(tenantId, key, holdId, creditAccountId, "ONUS_TRANSFER", correlationId);
        }
    }

    record PostJournal(String tenantId, String key, String paymentId, String holdId, String postingScheme,
                       String debitAccountId, String creditAccountId, Money amount, String correlationId) {
    }

    record ReleaseHold(String tenantId, String key, String holdId, String correlationId) {
    }

    record ExtendHold(String tenantId, String key, String holdId, Instant expiresAt, String correlationId) {
    }

    record ReleaseByKey(String tenantId, String key, String holdKey, String correlationId) {
    }

    record ReleaseByKeyResult(String holdKey, String status, String holdId) {
    }

    Hold place(PlaceHold command);

    Journal capture(CaptureHold command);

    Journal post(PostJournal command);

    Hold release(ReleaseHold command);

    Hold extend(ExtendHold command);

    ReleaseByKeyResult releaseByKey(ReleaseByKey command);

    List<String> sweepExpired(String tenantId, String correlationId);
}
