package com.horus.bap.paymentprocess.adapter.in.web;

import com.horus.bap.commons.money.Money;
import com.horus.bap.paymentprocess.domain.model.ExternalCreditor;
import com.horus.bap.paymentprocess.domain.model.LimitDecision;
import com.horus.bap.paymentprocess.domain.model.PaymentCase;
import com.fasterxml.jackson.annotation.JsonInclude;
import com.horus.bap.paymentprocess.domain.model.LimitRefusal;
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

    /**
     * The creditor the customer typed. {@code kind} is {@code ACCOUNT} (the default) for an account at another bank, whose name is not
     * checked with that bank yet (#362), or {@code OVERSEAS} (M6) for a beneficiary abroad: then {@code beneficiary}, {@code bank},
     * {@code country}, {@code quoteId}, {@code creditAmount}, {@code chargeBearer}, {@code purposeCode} and the optional
     * {@code proxyLookupId} are read and the account fields are not.
     */
    @JsonInclude(JsonInclude.Include.NON_NULL)
    record CreditorAccount(String kind, String accountNumber, String bankCode, String name, String country,
                           java.util.Map<String, Object> beneficiary, java.util.Map<String, Object> bank, String quoteId,
                           MoneyDto creditAmount, String chargeBearer, String purposeCode, String proxyLookupId) {
        /** An account at another bank. */
        CreditorAccount(String accountNumber, String bankCode, String name) {
            this(null, accountNumber, bankCode, name, null, null, null, null, null, null, null, null);
        }

        boolean overseas() {
            return "OVERSEAS".equals(kind);
        }
    }

    /**
     * An overseas beneficiary on a case read (M6): the country, the bank as typed, the name and the account masked. The account number,
     * IBAN and proxy value are returned masked only, the same as an account at another bank.
     */
    @JsonInclude(JsonInclude.Include.NON_NULL)
    record OverseasCreditorView(String country, String bank, String nameMasked, String accountMasked, String quoteId, MoneyDto creditAmount) {
        static OverseasCreditorView of(PaymentCase c) {
            if (!c.isOverseas()) {
                return null;
            }
            String bank = c.overseasBank();
            return new OverseasCreditorView(c.overseasCountry(), bank == null || bank.isBlank() ? null : bank,
                    ExternalCreditor.maskName(c.creditorName()), c.overseasAccountMasked(), c.overseasQuoteId(),
                    c.overseasCreditAmount() == null ? null : MoneyDto.of(c.overseasCreditAmount()));
        }
    }

    /** The account at another bank on a case read: the account number and the typed name are returned masked only. */
    record CreditorAccountView(String accountNumberMasked, String bankCode, String nameMasked) {
        static CreditorAccountView of(PaymentCase c) {
            return c.creditorBankCode() == null || c.isOverseas() ? null : new CreditorAccountView(ExternalCreditor.maskAccountNumber(c.creditorAccountId()),
                    c.creditorBankCode(), ExternalCreditor.maskName(c.creditorName()));
        }
    }

    /** A repeat: how often, and when it ends (a count, an end date, or neither for no end). */
    record RecurrenceDto(String frequency, Integer interval, Integer count, java.time.LocalDate endDate, String businessDayRule) {
    }

    record ScheduleDto(RecurrenceDto recurrence) {
    }

    record PaymentCommand(String paymentType, String debtorAccountId, String creditorAccountId, CreditorAccount creditorAccount,
                          MoneyDto instructedAmount, Remittance remittanceInformation, String endToEndId, String payeeId, String proxyLookupId, String qrPayload,
                          String channel, String billerCode, String billReference, java.time.LocalDate requestedExecutionDate,
                          ScheduleDto schedule) {
        /** A command with no schedule: a payment for today. */
        public PaymentCommand(String paymentType, String debtorAccountId, String creditorAccountId, CreditorAccount creditorAccount,
                              MoneyDto instructedAmount, Remittance remittanceInformation, String endToEndId, String payeeId,
                              String proxyLookupId, String qrPayload, String channel, String billerCode, String billReference) {
            this(paymentType, debtorAccountId, creditorAccountId, creditorAccount, instructedAmount, remittanceInformation, endToEndId,
                    payeeId, proxyLookupId, qrPayload, channel, billerCode, billReference, null, null);
        }

        /** A command with no biller named. */
        public PaymentCommand(String paymentType, String debtorAccountId, String creditorAccountId, CreditorAccount creditorAccount,
                              MoneyDto instructedAmount, Remittance remittanceInformation, String endToEndId, String payeeId,
                              String proxyLookupId, String qrPayload, String channel) {
            this(paymentType, debtorAccountId, creditorAccountId, creditorAccount, instructedAmount, remittanceInformation, endToEndId,
                    payeeId, proxyLookupId, qrPayload, channel, null, null, null, null);
        }


        /** The scanned QR payload is personal data and never printed. */
        @Override
        public String toString() {
            return "PaymentCommand[paymentType=" + paymentType + ", proxyLookupId=" + proxyLookupId + ", qrPayload=" + (qrPayload == null ? null : "****")
                    + ", billReference=" + (billReference == null ? null : "****") + "]";
        }
    }

    @JsonInclude(JsonInclude.Include.NON_NULL)
    /** The customer's one-time step-up token. It is never logged. */
    record StepUpCommand(String stepUpToken) {
        @Override
        public String toString() {
            return "StepUpCommand[stepUpToken=****]";
        }
    }

    /** The customer's answer to the repeat warning: true sends the payment, false ends it without sending. */
    record DuplicateAnswerCommand(Boolean confirmed) {
    }

    record DuplicateAnswerAccepted(String paymentId) {
    }

    /** The customer's own earlier payment, as the warning shows it: the payee masked as the server returns it (D-099), amount and time. */
    record EarlierPaymentDto(String payeeNameMasked, MoneyDto amount, Instant createdAt) {
    }

    /** Present on a case read only while the payment waits for the answer to the repeat warning. */
    record DuplicateDto(EarlierPaymentDto earlier) {
        static DuplicateDto of(com.horus.bap.paymentprocess.application.port.out.DuplicatePrompts.Prompt p) {
            return new DuplicateDto(new EarlierPaymentDto(p.payeeNameMasked(), MoneyDto.of(p.amount()), p.earlierCreatedAt()));
        }
    }

    /**
     * Present on a case read only while the payment is held for a call-back (#304, D-105): when the bank will call and when it cancels the
     * payment if it has not reached the customer. Nothing says why: no score, signal or reason.
     */
    record HoldDto(Instant callBackBy, Instant holdExpiresAt) {
        static HoldDto of(com.horus.bap.paymentprocess.application.port.out.CallBackHoldGateway.Hold h) {
            return new HoldDto(h.callBackBy(), h.holdExpiresAt());
        }
    }

    /** One of the customer's payments held for a call-back (#304, D-105). The two times and the payment; nothing says why. */
    @JsonInclude(JsonInclude.Include.NON_NULL)
    record HeldPaymentDto(String paymentId, String paymentType, MoneyDto instructedAmount, CreditorAccountView creditorAccount, String creditorAccountId,
                          Instant createdAt, HoldDto hold, OverseasCreditorView overseasCreditor) {
        static HeldPaymentDto of(PaymentCase c, HoldDto hold) {
            CreditorAccountView other = CreditorAccountView.of(c);
            return new HeldPaymentDto(c.paymentId(), c.paymentType(), MoneyDto.of(c.amount()), other, other == null ? c.creditorAccountId() : null,
                    c.createdAt(), hold, OverseasCreditorView.of(c));
        }
    }

    /** One of the customer's payments to confirm, or not confirmed in time (#716, D-155). Nothing says what came before. */
    @JsonInclude(JsonInclude.Include.NON_NULL)
    record PaymentToConfirmDto(String paymentId, String paymentType, Boolean scannedQr, MoneyDto instructedAmount, String debtorAccountId,
                               String creditorAccountId, CreditorAccountView creditorAccount, String payeeNameMasked, String payeeId,
                               Instant createdAt, Instant confirmBy, String state) {
        static PaymentToConfirmDto of(PaymentCase c, com.horus.bap.paymentprocess.application.port.out.StepUpRequirements.ToConfirm w) {
            CreditorAccountView other = CreditorAccountView.of(c);
            return new PaymentToConfirmDto(c.paymentId(), c.paymentType(), c.qrRef() == null ? null : Boolean.TRUE, MoneyDto.of(c.amount()), c.debtorAccountId(),
                    other == null && !c.isOverseas() ? c.creditorAccountId() : null, other,
                    c.creditorName() == null ? null : ExternalCreditor.maskName(c.creditorName()),
                    c.payeeId() == null || c.payeeId().isBlank() ? null : c.payeeId(), c.createdAt(), w.confirmBy(),
                    w.waiting() ? "WAITING" : "NOT_CONFIRMED");
        }
    }

    record HeldPaymentList(java.util.List<HeldPaymentDto> data, java.util.List<PaymentToConfirmDto> toConfirm) {
    }

    /** The creditor as stored, unmasked: {@code accountNumber} and, for an account at another bank, its {@code bankCode}. */
    @JsonInclude(JsonInclude.Include.NON_NULL)
    record CreditorRefDto(String accountNumber, String bankCode, String proxyLookupId, String creditorRef, OverseasCreditorView overseasCreditor,
                          String billerCode) {
        @Override
        public String toString() {
            return "CreditorRefDto[bankCode=" + bankCode + "]";
        }
    }

    record StepUpAccepted(String paymentId) {
    }

    @JsonInclude(JsonInclude.Include.NON_NULL)
    record RequestState(String state, String paymentId) {
    }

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

    /**
     * The limits as the customer sees them; {@code resetsAt} is when the day's total starts again and {@code sendable} the most one payment
     * can be now. Without {@code sendable} there are no figures at all: a case that began before it was recorded, or a refusal by the payment
     * hub, only holds the limits of the payment type, and those are not what refused (#628, #632). {@code ownLimit} is there only when true.
     */
    @JsonInclude(JsonInclude.Include.NON_NULL)
    record LimitDetailDto(MoneyDto daily, MoneyDto usedToday, MoneyDto remaining, Instant resetsAt, MoneyDto perPayment, MoneyDto sendable,
                          Boolean ownLimit) {
        static LimitDetailDto of(PaymentCase c) {
            LimitDecision.Detail d = c.limitDecision() == null ? null : c.limitDecision().detail();
            if (d == null || d.sendable() == null
                    || !(LimitRefusal.DAILY.equals(c.reasonCode()) || LimitRefusal.PER_PAYMENT.equals(c.reasonCode()))) {
                return null;
            }
            return new LimitDetailDto(MoneyDto.of(d.daily()), MoneyDto.of(d.usedToday()), MoneyDto.of(d.remaining()), d.resetsAt(),
                    d.perPayment() == null ? null : MoneyDto.of(d.perPayment()), MoneyDto.of(d.sendable()), d.ownLimit() ? Boolean.TRUE : null);
        }
    }

    /** What a payment in PENDING_AUTH asks of the customer: STEP_UP, or SIGNING over the amount and payee the case shows (#301). */
    @JsonInclude(JsonInclude.Include.NON_NULL)
    record AuthenticationDto(String kind, String reasonCode) {
    }

    @JsonInclude(JsonInclude.Include.NON_NULL)
    record CaseDto(String paymentId, String status, String paymentType, String debtorAccountId, String creditorAccountId,
                   CreditorAccountView creditorAccount, MoneyDto instructedAmount, Remittance remittanceInformation, String reasonCode, String reasonMessage,
                   LimitDecisionDto limitDecision, LimitDetailDto limit, String uetr, Instant createdAt, Instant completedAt, Boolean scannedQr,
                   AuthenticationDto authentication, Instant opensAt, DuplicateDto duplicate, HoldDto hold,
                   java.time.LocalDate scheduledFor, String standingInstructionId, OverseasCreditorView overseasCreditor) {
        CaseDto withoutScheduledFor() {
            return new CaseDto(paymentId, status, paymentType, debtorAccountId, creditorAccountId, creditorAccount, instructedAmount,
                    remittanceInformation, reasonCode, reasonMessage, limitDecision, limit, uetr, createdAt, completedAt, scannedQr, authentication,
                    opensAt, duplicate, hold, null, standingInstructionId, overseasCreditor);
        }

        static CaseDto of(PaymentCase c) {
            return of(c, false, null);
        }

        static CaseDto of(PaymentCase c, boolean awaitingConfirmation, AuthenticationDto authentication) {
            return of(c, awaitingConfirmation, authentication, null);
        }

        /** A pending case whose order waits for the customer's step-up shows as PENDING_AUTH; a finished case never does. */
        static CaseDto of(PaymentCase c, boolean awaitingConfirmation, AuthenticationDto authentication, DuplicateDto duplicate) {
            return of(c, awaitingConfirmation, authentication, duplicate, null);
        }

        static CaseDto of(PaymentCase c, boolean awaitingConfirmation, AuthenticationDto authentication, DuplicateDto duplicate,
                          HoldDto hold) {
            CreditorAccountView other = CreditorAccountView.of(c);
            String status = awaitingConfirmation && c.status() == com.horus.bap.paymentprocess.domain.model.CaseStatus.PENDING
                    ? "PENDING_AUTH" : c.status().name();
            return new CaseDto(c.paymentId(), status, c.paymentType(), c.debtorAccountId(),
                    other == null ? c.creditorAccountId() : null, other, MoneyDto.of(c.amount()), c.remittanceInformation() == null ? null : new Remittance(c.remittanceInformation()),
                    c.reasonCode(), c.reasonMessage(), LimitDecisionDto.of(c.limitDecision()), LimitDetailDto.of(c), c.uetr(), c.createdAt(), c.completedAt(), c.qrRef() == null ? null : Boolean.TRUE,
                    status.equals("PENDING_AUTH") ? authentication : null, "COOLING_OFF_ACTIVE".equals(c.reasonCode()) ? c.opensAt() : null,
                    c.status() == com.horus.bap.paymentprocess.domain.model.CaseStatus.PENDING ? duplicate : null,
                    c.status() == com.horus.bap.paymentprocess.domain.model.CaseStatus.PENDING ? hold : null,
                    c.schedule().executionDate(), c.schedule().standingInstructionId(), OverseasCreditorView.of(c));
        }
    }
}
