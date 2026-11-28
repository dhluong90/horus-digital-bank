package com.horus.bap.paymentprocess.adapter.in.web;

import com.horus.bap.commons.money.Money;
import com.horus.bap.paymentprocess.domain.model.LimitDecision;
import com.horus.bap.paymentprocess.domain.model.PaymentCase;
import com.fasterxml.jackson.annotation.JsonInclude;
import java.time.Instant;

/** Wire shapes of the payment-process API (api/openapi.yaml). Money is {currency, amountMinor}. */
final class Dtos {

    private Dtos() {
    }

    record MoneyDto(String currency, long amountMinor) {
        static MoneyDto of(Money m) {
            return new MoneyDto(m.currency().getCurrencyCode(), m.minorUnits());
        }
    }

    @JsonInclude(JsonInclude.Include.NON_NULL)
    record Remittance(String unstructured) {
    }

    record PaymentCommand(String paymentType, String debtorAccountId, String creditorAccountId, MoneyDto instructedAmount,
                          Remittance remittanceInformation, String endToEndId) {
    }

    @JsonInclude(JsonInclude.Include.NON_NULL)
    record Accepted(String paymentId, String status, String uetr) {
        static Accepted of(PaymentCase c) {
            return new Accepted(c.paymentId(), c.status().name(), c.uetr());
        }
    }

    @JsonInclude(JsonInclude.Include.NON_NULL)
    record LimitDecisionDto(String ruleSet, int ruleSetVersion, String outcome, String ruleId) {
        static LimitDecisionDto of(LimitDecision d) {
            return d == null ? null : new LimitDecisionDto(d.ruleSet(), d.ruleSetVersion(), d.outcome(), d.ruleId());
        }
    }

    /** The daily limit as the customer sees it; {@code resetsAt} is when the day's total starts again. */
    record LimitDetailDto(MoneyDto daily, MoneyDto usedToday, MoneyDto remaining, Instant resetsAt) {
        static LimitDetailDto of(PaymentCase c) {
            LimitDecision.Detail d = c.limitDecision() == null ? null : c.limitDecision().detail();
            if (d == null || !"LIMIT_EXCEEDED".equals(c.reasonCode())) {
                return null;
            }
            return new LimitDetailDto(MoneyDto.of(d.daily()), MoneyDto.of(d.usedToday()), MoneyDto.of(d.remaining()), d.resetsAt());
        }
    }

    @JsonInclude(JsonInclude.Include.NON_NULL)
    record CaseDto(String paymentId, String status, String paymentType, String debtorAccountId, String creditorAccountId,
                   MoneyDto instructedAmount, Remittance remittanceInformation, String reasonCode, String reasonMessage,
                   LimitDecisionDto limitDecision, LimitDetailDto limit, String uetr, Instant createdAt, Instant completedAt) {
        static CaseDto of(PaymentCase c) {
            return new CaseDto(c.paymentId(), c.status().name(), c.paymentType(), c.debtorAccountId(), c.creditorAccountId(),
                    MoneyDto.of(c.amount()), c.remittanceInformation() == null ? null : new Remittance(c.remittanceInformation()),
                    c.reasonCode(), c.reasonMessage(), LimitDecisionDto.of(c.limitDecision()), LimitDetailDto.of(c), c.uetr(), c.createdAt(), c.completedAt());
        }
    }
}
