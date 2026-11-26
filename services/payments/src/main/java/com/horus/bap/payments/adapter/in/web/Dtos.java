package com.horus.bap.payments.adapter.in.web;

import com.horus.bap.commons.money.Money;
import com.horus.bap.payments.application.port.in.OrderUseCase.Created;
import com.horus.bap.payments.domain.model.PaymentOrder;
import java.time.Instant;

/** Wire shapes of the payments API (api/openapi.yaml). Money is {currency, amountMinor}. */
final class Dtos {

    private Dtos() {
    }

    record MoneyDto(String currency, long amountMinor) {
        static MoneyDto of(Money m) {
            return new MoneyDto(m.currency().getCurrencyCode(), m.minorUnits());
        }
    }

    record OrderRequest(String paymentId, String paymentType, String partyId, String debtorAccountId, String creditorAccountId,
                        MoneyDto instructedAmount, String remittanceInformation, String endToEndId, String uetr) {
    }

    record CompleteOrder(String holdId, String journalId) {
    }

    record RejectOrder(String reasonCode, String reasonMessage) {
    }

    record OrderDto(String paymentId, String status, String paymentType, String partyId, String debtorAccountId,
                    String creditorAccountId, MoneyDto instructedAmount, MoneyDto projectedDailyTotal, String remittanceInformation,
                    String holdId, String journalId, String reasonCode, String reasonMessage, String uetr, Instant createdAt,
                    Instant completedAt) {
        static OrderDto of(Created c) {
            PaymentOrder o = c.order();
            return new OrderDto(o.paymentId(), o.status().name(), o.paymentType(), o.partyId(), o.debtorAccountId(),
                    o.creditorAccountId(), MoneyDto.of(o.amount()), MoneyDto.of(c.projectedDailyTotal()), o.remittanceInformation(),
                    o.holdId(), o.journalId(), o.reasonCode(), o.reasonMessage(), o.uetr(), o.createdAt(), o.completedAt());
        }
    }
}
