package com.horus.bap.paymentprocess.application.port.out;

import com.horus.bap.commons.money.Money;
import java.time.Instant;
import java.util.UUID;

/** Sanctions and watchlist screening port ({@code POST /screening/v1/screen}, W26). */
public interface ScreeningPort {

    enum ScreeningDirection {
        OUTBOUND,
        INBOUND
    }

    enum ScreeningStatus {
        CLEAR,
        POSSIBLE_HIT,
        TRUE_HIT,
        ERROR
    }

    record ScreeningRequest(
            String partyId,
            ScreeningDirection direction,
            String counterpartyName,
            String countryCode,
            String remittance,
            Money amount) {
    }

    record ScreeningDecision(
            ScreeningStatus status,
            String screeningRef,
            String matchedList,
            int score,
            Instant checkedAt,
            String reasonCode,
            String reasonMessage) {

        public static ScreeningDecision unavailable(String reasonMessage) {
            return new ScreeningDecision(
                    ScreeningStatus.ERROR,
                    null,
                    null,
                    0,
                    null,
                    "SCREENING_UNAVAILABLE",
                    reasonMessage);
        }
    }

    ScreeningDecision screen(String tenantId, String idempotencyKey, ScreeningRequest request);

    default ScreeningDecision screen(ScreeningRequest request) {
        return screen(null, UUID.randomUUID().toString(), request);
    }
}
