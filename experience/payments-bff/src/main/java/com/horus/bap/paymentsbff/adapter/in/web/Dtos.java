package com.horus.bap.paymentsbff.adapter.in.web;

import com.fasterxml.jackson.annotation.JsonInclude;
import com.horus.bap.commons.money.Money;
import com.horus.bap.paymentsbff.domain.model.PaymentStatus;
import java.time.Instant;

/** Wire shapes of the payments-bff API (api/openapi.yaml). Money is {currency, amountMinor}. */
final class Dtos {

    private Dtos() {
    }

    record MoneyDto(String currency, long amountMinor) {
        static MoneyDto of(Money m) {
            return new MoneyDto(m.currency().getCurrencyCode(), m.minorUnits());
        }
    }

    record PaymentRequest(String type, String fromAccountId, String toAccountId, MoneyDto amount, String reference) {
    }

    record PaymentAccepted(String paymentId, String status) {
    }

    record LimitDetail(MoneyDto daily, MoneyDto usedToday, MoneyDto remaining, Instant resetsAt) {
        static LimitDetail of(PaymentStatus.LimitDetail l) {
            return l == null ? null
                    : new LimitDetail(MoneyDto.of(l.daily()), MoneyDto.of(l.usedToday()), MoneyDto.of(l.remaining()), l.resetsAt());
        }
    }

    @JsonInclude(JsonInclude.Include.NON_NULL)
    record Status(String paymentId, String status, String type, String fromAccountId, String toAccountId, MoneyDto amount,
                  String reference, String reasonCode, String reasonMessage, LimitDetail limit, Instant createdAt,
                  Instant completedAt) {
        static Status of(PaymentStatus s) {
            return new Status(s.paymentId(), s.status().name(), s.type(), s.fromAccountId(), s.toAccountId(), MoneyDto.of(s.amount()),
                    s.reference(), s.reasonCode(), s.reasonMessage(), LimitDetail.of(s.limit()), s.createdAt(), s.completedAt());
        }
    }
}
