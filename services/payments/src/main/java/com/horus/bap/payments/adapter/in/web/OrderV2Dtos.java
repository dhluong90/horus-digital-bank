package com.horus.bap.payments.adapter.in.web;

import com.horus.bap.commons.money.Money;
import com.horus.bap.payments.application.port.in.OrderV2UseCase.View;
import com.horus.bap.payments.application.service.OrderV2Service;
import com.horus.bap.payments.domain.model.HolderNameMask;
import com.horus.bap.payments.domain.model.v2.PaymentOrderV2;
import com.horus.bap.payments.domain.model.v2.SubmissionV2;
import java.time.Instant;
import java.time.LocalDate;
import java.util.List;
import java.util.Map;

/** Wire shapes of the Payment Order v2 API (api/openapi.yaml, tag payment-orders-v2). */
final class OrderV2Dtos {

    private OrderV2Dtos() {
    }

    record MoneyV2(String currency, Long amountMinor) {
        static MoneyV2 of(Money m) {
            return m == null ? null : new MoneyV2(m.currency().getCurrencyCode(), m.minorUnits());
        }
    }

    record DebtorAccountV2(String accountId, String name) {
    }

    record RemittanceV2(String unstructured, String creditorReference) {
    }

    record CreateV2(String paymentId, String paymentType, String partyId, String payeeId, DebtorAccountV2 debtorAccount,
                    MoneyV2 amount, Map<String, Object> creditor, RemittanceV2 remittance, String uetr, String endToEndId,
                    LocalDate requestedExecutionDate, Map<String, Object> schedule) {
    }

    record CancelV2(String partyId) {
    }

    record ScheduleDto(String standingInstructionId, Integer occurrence) {
    }

    record ValidateV2(String creditorDisplayName) {
    }

    record ReviewV2(String reviewCaseId, Boolean waitsForDecision) {
    }

    record BlockV2(String reasonCode, String reviewCaseId, Boolean onlyIfHeld) {
    }

    /** The customer's one-time step-up token (#381); payments spends it at iam, the caller never names the authorisation. */
    record SignV2(String stepUpToken) {
    }

    /** The step-up that signed the order, as iam answered it. */
    record AuthorisationV2(String authorisationRef, String authMethod, Instant signedAt) {
    }

    /** Optional body of {@code :request-authorisation}: the reservation to keep until the order ends (#716). */
    record RequestAuthorisationV2(String limitReservationId) {
    }

    record AuthoriseV2(String limitReservationId, String holdReference) {
    }

    record RejectV2(String reasonCode, String reasonMessage, String ruleSet) {
    }

    record ResolveV2(String outcome, String evidenceRef, String repairItemId, String makerId, String checkerId, String reasonCode) {
    }

    record SubmissionDto(String state, String serviceLevel, String hubReference, String hubStatus, Instant validUntil,
                         Instant submittedAt, Instant statusAt) {
        static SubmissionDto of(SubmissionV2 s) {
            return s == null ? null : new SubmissionDto(s.state().name(), s.serviceLevel(), s.hubReference(),
                    s.hubStatus() == null ? null : s.hubStatus().name(), s.validUntil(), s.submittedAt(), s.statusAt());
        }
    }

    record OrderV2Dto(String paymentId, String status, String paymentType, String partyId, Map<String, String> debtorAccount,
                      MoneyV2 amount, Map<String, Object> creditor, String creditorDisplayName, RemittanceV2 remittance, String uetr,
                      String endToEndId, LocalDate requestedExecutionDate, ScheduleDto schedule, MoneyV2 projectedDailyTotal,
                      String limitReservationId, String holdReference, boolean hubPending, SubmissionDto submission, String reasonCode, String reasonMessage,
                      String isoReasonCode, AuthorisationV2 authorisation, Instant createdAt, Instant updatedAt, Instant authorisedAt,
                      Instant settledAt, Instant holdEndsAt, Instant validUntil) {
        /** The same order with the end of its hold for a check (#674); only a service caller reading a held order gets it. */
        OrderV2Dto withHoldEndsAt(Instant endsAt) {
            return new OrderV2Dto(paymentId, status, paymentType, partyId, debtorAccount, amount, creditor, creditorDisplayName, remittance,
                    uetr, endToEndId, requestedExecutionDate, schedule, projectedDailyTotal, limitReservationId, holdReference, hubPending,
                    submission, reasonCode, reasonMessage, isoReasonCode, authorisation, createdAt, updatedAt, authorisedAt, settledAt, endsAt, validUntil);
        }

        /** The same order with the time its rate ends (#716); only a service caller gets it. */
        OrderV2Dto withValidUntil(Instant until) {
            return new OrderV2Dto(paymentId, status, paymentType, partyId, debtorAccount, amount, creditor, creditorDisplayName, remittance,
                    uetr, endToEndId, requestedExecutionDate, schedule, projectedDailyTotal, limitReservationId, holdReference, hubPending,
                    submission, reasonCode, reasonMessage, isoReasonCode, authorisation, createdAt, updatedAt, authorisedAt, settledAt, holdEndsAt,
                    until);
        }

        static OrderV2Dto of(View v) {
            PaymentOrderV2 o = v.order();
            RemittanceV2 remittance = o.remittance() == null && o.creditorReference() == null ? null
                    : new RemittanceV2(o.remittance(), o.creditorReference());
            AuthorisationV2 auth = o.authorisationRef() == null ? null : new AuthorisationV2(o.authorisationRef(), o.authMethod(), o.signedAt());
            return new OrderV2Dto(o.paymentId(), o.status().name(), o.paymentType(), o.partyId(), Map.of("accountId", o.debtorAccountId()),
                    MoneyV2.of(o.amount()), visible(o.creditor()), o.creditorDisplayName(), remittance, o.uetr(), o.endToEndId(),
                    o.requestedExecutionDate(),
                    v.schedule() == null || v.schedule().standingInstructionId() == null ? null
                            : new ScheduleDto(v.schedule().standingInstructionId(), v.schedule().occurrence()),
                    MoneyV2.of(v.projectedDailyTotal()), o.limitReservationId(), o.holdReference(),
                    o.hubPending(), SubmissionDto.of(o.submission()), o.reasonCode(), o.reasonMessage(), o.isoReasonCode(), auth,
                    o.createdAt(), o.updatedAt(), o.authorisedAt(), o.settledAt(), null, null);
        }
    }

    /** The settlement destination the service keeps for a biller is not part of the order's creditor as the channel sees it. */
    static Map<String, Object> visible(Map<String, Object> creditor) {
        Map<String, Object> shown = new java.util.LinkedHashMap<>(creditor);
        shown.keySet().removeIf(k -> k.startsWith("settlement") || k.equals("billReferenceEnc") || k.equals("billReferenceKey")
                || k.equals("billerKind") || k.equals("creditorRef"));
        // The full name of a holder at this bank stays with the bank; the customer confirmed the masked one (#744).
        if (shown.remove(OrderV2Service.NAME_FROM_BANK) != null && shown.get("name") instanceof String name) {
            shown.put("name", HolderNameMask.mask(name));
        }
        if (shown.get("billReference") instanceof String ref) {
            shown.put("billReference", ref.length() <= 4 ? "****" : "*".repeat(ref.length() - 4) + ref.substring(ref.length() - 4));
        }
        // An overseas beneficiary's account number and IBAN are shown by their last four, like a bill reference.
        if (shown.get("beneficiary") instanceof Map<?, ?> b) {
            Map<String, Object> masked = new java.util.LinkedHashMap<>();
            // The sealed copies, the keyed indexes and the address never reach a channel; the name is shown as stored, initials only.
            b.forEach((k, v) -> masked.put(String.valueOf(k), v));
            masked.keySet().removeIf(k -> k.endsWith("Enc") || k.endsWith("Key"));
            for (String f : new String[] {"accountNumber", "iban"}) {
                if (masked.get(f) instanceof String n) {
                    masked.put(f, n.length() <= 4 ? "****" : "*".repeat(n.length() - 4) + n.substring(n.length() - 4));
                }
            }
            shown.put("beneficiary", masked);
        }
        return shown;
    }

    record OrderPageV2(List<OrderV2Dto> data, String nextCursor, boolean hasNext) {
    }
}
