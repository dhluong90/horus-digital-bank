package com.horus.bap.paymentsbff.adapter.in.web;

import com.fasterxml.jackson.annotation.JsonInclude;
import com.horus.bap.commons.money.Money;
import com.horus.bap.paymentsbff.domain.model.FastParticipant;
import com.horus.bap.paymentsbff.domain.model.OwnBankName;
import com.horus.bap.paymentsbff.domain.model.Payee;
import com.horus.bap.paymentsbff.domain.model.PaymentStatus;
import com.horus.bap.paymentsbff.domain.model.ProxyLookup;
import java.time.Instant;
import java.util.List;

/** Wire shapes of the payments-bff API (api/openapi.yaml). Money is {currency, amountMinor}. */
final class Dtos {

    private Dtos() {
    }

    /** The list of types a read-back may show is fixed (additive contract): a payment abroad reads back as an other-bank payment, and its `creditor` view says more. */
    static String readBackType(String type) {
        return PaymentStatus.isOverseas(type) ? "SG_FAST_ACCOUNT" : type;
    }

    record MoneyDto(String currency, long amountMinor) {
        static MoneyDto of(Money m) {
            return new MoneyDto(m.currency().getCurrencyCode(), m.minorUnits());
        }
    }

    /**
     * The creditor the customer typed. {@code kind} OVERSEAS is a beneficiary abroad (M6): the maps are passed to payment-process as typed,
     * and the whole is personal data, so {@code toString} prints the kind, country and quote only.
     */
    record CreditorAccountDto(String kind, String accountNumber, String bankCode, String name, String country, java.util.Map<String, Object> beneficiary,
                              java.util.Map<String, Object> bank, String quoteId, MoneyDto creditAmount, String chargeBearer, String purposeCode,
                              String proxyLookupId) {
        CreditorAccountDto(String accountNumber, String bankCode, String name) {
            this(null, accountNumber, bankCode, name, null, null, null, null, null, null, null, null);
        }

        boolean overseasKind() {
            return "OVERSEAS".equals(kind);
        }

        /** True when any field of a beneficiary abroad is set. */
        boolean hasOverseasFields() {
            return country != null || beneficiary != null || bank != null || quoteId != null || creditAmount != null || chargeBearer != null
                    || purposeCode != null || proxyLookupId != null;
        }

        @Override
        public String toString() {
            return "CreditorAccountDto[kind=" + kind + ", country=" + country + ", quoteId=" + quoteId + "]";
        }
    }

    /** The beneficiary abroad as the process masked it, with the version the app sends back when it signs (M6). Never the digest. */
    @JsonInclude(JsonInclude.Include.NON_NULL)
    record OverseasCreditorView(String country, String bank, String nameMasked, String accountMasked, String quoteId, MoneyDto creditAmount,
                                String caseVersion) {
        static OverseasCreditorView of(PaymentStatus s) {
            var v = s.overseas();
            return v == null ? null : new OverseasCreditorView(v.country(), v.bank(), v.nameMasked(), v.accountMasked(), v.quoteId(),
                    v.creditAmount() == null ? null : MoneyDto.of(v.creditAmount()), v.caseVersion(s.paymentId(), s.type(), s.amount()));
        }
    }

    record RecurrenceDto(String frequency, Integer interval, Integer count, java.time.LocalDate endDate, String businessDayRule) {
    }

    record PaymentRequest(String type, String fromAccountId, String toAccountId, CreditorAccountDto creditorAccount, MoneyDto amount,
                          String reference, String payeeId, String lookupId, String qrPayload, String billerCode, String billReference,
                          java.time.LocalDate requestedExecutionDate, RecurrenceDto recurrence) {
        /** The scanned QR payload and the bill reference are personal data; they are never printed. */
        @Override
        public String toString() {
            return "PaymentRequest[type=" + type + ", lookupId=" + lookupId + ", qrPayload=" + (qrPayload == null ? null : "****")
                    + ", billReference=" + (billReference == null ? null : "****") + "]";
        }
    }

    record BillerDto(String billerCode, String billerName, String kind, String referenceRegex, String referenceCheck) {
        static BillerDto of(com.horus.bap.paymentsbff.domain.model.Biller b) {
            return new BillerDto(b.billerCode(), b.billerName(), b.kind(), b.referenceRegex(), b.referenceCheck());
        }
    }

    record BillerList(List<BillerDto> data) {
    }

    record BillerReference(String reference) {
        /** The reference can be a card number; it is never printed. */
        @Override
        public String toString() {
            return "BillerReference[reference=****]";
        }
    }

    @JsonInclude(JsonInclude.Include.NON_NULL)
    record BillerFiguresDto(MoneyDto statementBalance, MoneyDto minimumDue, MoneyDto instalment, java.time.LocalDate dueDate) {
        static BillerFiguresDto of(com.horus.bap.paymentsbff.domain.model.BillerFigures f) {
            return new BillerFiguresDto(f.statementBalance() == null ? null : MoneyDto.of(f.statementBalance()),
                    f.minimumDue() == null ? null : MoneyDto.of(f.minimumDue()), f.instalment() == null ? null : MoneyDto.of(f.instalment()),
                    f.dueDate());
        }
    }

    record LookupRequest(String method, String value, String qrPayload) {
    }

    @JsonInclude(JsonInclude.Include.NON_NULL)
    record QrDto(String resolvedMethod, String merchantName, MoneyDto amount, String reference, boolean amountEditable) {
    }

    /** The masked name and the opaque id; no account number and no bank code, ever. */
    @JsonInclude(JsonInclude.Include.NON_NULL)
    record LookupDto(String lookupId, String method, String proxyType, String proxyValueMasked, String payeeNameMasked, boolean onUs,
                     String status, QrDto qr, Instant expiresAt, Instant createdAt, Instant confirmedAt) {
        static LookupDto of(ProxyLookup l) {
            QrDto qr = l.qr() == null ? null : new QrDto(l.qr().resolvedMethod(), l.qr().merchantName(),
                    l.qr().amount() == null ? null : MoneyDto.of(l.qr().amount()), l.qr().reference(), l.qr().amountEditable());
            return new LookupDto(l.lookupId(), l.method(), l.proxyType(), l.proxyValueMasked(), l.payeeNameMasked(), l.onUs(), l.status(), qr,
                    l.expiresAt(), l.createdAt(), l.confirmedAt());
        }
    }

    /** The holder's name; personal data, so {@code toString} omits it. */
    record OwnBankNameDto(String accountNumber, String holderName) {
        static OwnBankNameDto of(OwnBankName n) {
            return new OwnBankNameDto(n.accountNumber(), n.holderName());
        }

        @Override
        public String toString() {
            return "OwnBankNameDto[accountNumber=" + accountNumber + "]";
        }
    }

    record ParticipantDto(String bankCode, String bankName, String bic, String accountFormatRegex, int minLength, int maxLength, boolean active) {
        static ParticipantDto of(FastParticipant p) {
            return new ParticipantDto(p.bankCode(), p.bankName(), p.bic(), p.accountFormatRegex(), p.minLength(), p.maxLength(), p.active());
        }
    }

    record ParticipantList(List<ParticipantDto> data) {
    }

    /** {@code displayName}, {@code paidLike} and {@code proxyMethods} are set only for a type the bank added by configuration (#682). */
    @JsonInclude(JsonInclude.Include.NON_NULL)
    record MethodDto(String type, boolean available, String displayName, String paidLike, List<String> proxyMethods) {
    }

    record MethodList(List<MethodDto> data, boolean directDebitsOffered) {
    }

    @JsonInclude(JsonInclude.Include.NON_NULL)
    record PayeeDto(String payeeId, String name, String accountId, String bankCode, String proxyType, String proxyValue, boolean thirdParty,
                    Instant addedAt, boolean newPayee) {
        static PayeeDto of(Payee p) {
            return new PayeeDto(p.payeeId(), p.name(), p.accountId(), p.bankCode(), p.proxyType(), p.proxyValue(), p.thirdParty(), p.addedAt(),
                    p.newPayee());
        }
    }

    record PayeeList(List<PayeeDto> data) {
    }

    @JsonInclude(JsonInclude.Include.NON_NULL)
    record RequestState(String state, String paymentId) {
    }

    record PaymentAccepted(String paymentId, String status) {
    }

    @JsonInclude(JsonInclude.Include.NON_NULL)
    record LimitDetail(MoneyDto daily, MoneyDto usedToday, MoneyDto remaining, Instant resetsAt, MoneyDto perPayment, MoneyDto sendable,
                       Boolean ownLimit) {
        static LimitDetail of(PaymentStatus.LimitDetail l) {
            return l == null ? null
                    : new LimitDetail(MoneyDto.of(l.daily()), MoneyDto.of(l.usedToday()), MoneyDto.of(l.remaining()), l.resetsAt(),
                            l.perPayment() == null ? null : MoneyDto.of(l.perPayment()),
                            l.sendable() == null ? null : MoneyDto.of(l.sendable()), l.ownLimit() ? Boolean.TRUE : null);
        }
    }

    @JsonInclude(JsonInclude.Include.NON_NULL)
    record Status(String paymentId, String status, String type, String fromAccountId, String toAccountId, MoneyDto amount,
                  String reference, String reasonCode, String reasonMessage, LimitDetail limit, Instant createdAt,
                  Instant completedAt, Authentication authentication, Instant opensAt, Hold hold, Duplicate duplicate,
                  java.time.LocalDate scheduledFor, java.time.LocalDate runsOn, OverseasCreditorView creditor, String channelType,
                  String hubReference) {
        static Status of(PaymentStatus s) {
            return new Status(s.paymentId(), s.status().name(), readBackType(s.type()), s.fromAccountId(), s.toAccountId(), MoneyDto.of(s.amount()),
                    s.reference(), com.horus.bap.paymentsbff.domain.model.RefusalWording.publicCode(s.reasonCode()), s.reasonCode() == null ? null : com.horus.bap.paymentsbff.domain.model.RefusalWording.forCustomer(s.reasonCode(), s.limit()), LimitDetail.of(s.limit()), s.createdAt(), s.completedAt(),
                    s.authKind() == null ? null : new Authentication(s.authKind()),
                    // Only the one code carries it; the server computed it and the app never adds or subtracts (D-104).
                    "COOLING_OFF_ACTIVE".equals(s.reasonCode()) ? s.opensAt() : null,
                    // Only a PENDING payment is held; the two times are the server's and nothing says why (D-105).
                    s.status() == PaymentStatus.State.PENDING && s.hold() != null ? Hold.of(s.hold()) : null,
                    // Only a pending payment waits for the answer; the earlier payment is the customer's own and masked as the server sent it.
                    s.status() == PaymentStatus.State.PENDING && s.duplicateOf() != null ? Duplicate.of(s.duplicateOf()) : null,
                    s.scheduledFor(), null, OverseasCreditorView.of(s), s.channelType(),
                    s.status() == PaymentStatus.State.COMPLETED ? s.hubReference() : null);
        }

        /** The same status with the day it will run, after the calendar moved a weekend or holiday (D-111). */
        Status withRunsOn(java.time.LocalDate day) {
            return new Status(paymentId, status, type, fromAccountId, toAccountId, amount, reference, reasonCode, reasonMessage, limit,
                    createdAt, completedAt, authentication, opensAt, hold, duplicate, scheduledFor, day, creditor, channelType, hubReference);
        }
    }

    /** A payment held for a call-back (#304): "We will call you by <callBackBy>"; if not reached by <holdExpiresAt> it is cancelled. */
    @JsonInclude(JsonInclude.Include.NON_NULL)
    record Hold(Instant callBackBy, Instant holdExpiresAt, CallBackContactDto contact) {
        Hold(Instant callBackBy, Instant holdExpiresAt) {
            this(callBackBy, holdExpiresAt, null);
        }

        static Hold of(PaymentStatus.Hold h) {
            return new Hold(h.callBackBy(), h.holdExpiresAt(), h.contact() == null ? null : new CallBackContactDto(h.contact().phoneMasked(), h.contact().bankName()));
        }
    }

    /** Who calls and on which number (screen 25): the bank's name and the customer's mobile number masked by the customer service. */
    record CallBackContactDto(String phoneMasked, String bankName) {
    }

    /** One held payment for Home (screen 26) and Activity (screen 27). Fixed words; the app puts the formatted {@code holdExpiresAt} where the notice says so. */
    @JsonInclude(JsonInclude.Include.NON_NULL)
    record HeldPaymentDto(String paymentId, String status, String type, String toAccountId, MoneyDto amount, Instant createdAt, Hold hold,
                          String title, String notice, String channelType) {
        static HeldPaymentDto of(com.horus.bap.paymentsbff.domain.model.HeldPayment p) {
            return new HeldPaymentDto(p.paymentId(), "PENDING", readBackType(p.type()), p.toAccountId(), MoneyDto.of(p.amount()), p.createdAt(), Hold.of(p.hold()),
                    com.horus.bap.paymentsbff.domain.model.HeldWording.TITLE, com.horus.bap.paymentsbff.domain.model.HeldWording.NOTICE, p.channelType());
        }
    }

    /** One payment the customer still has to confirm, or did not confirm in time (#716, D-155). */
    @JsonInclude(JsonInclude.Include.NON_NULL)
    record PaymentToConfirmDto(String paymentId, String type, String channelType, String fromAccountId, String toAccountId,
                               String payeeNameMasked, String payeeId, MoneyDto amount, Instant createdAt, Instant confirmBy, String state) {
        static PaymentToConfirmDto of(com.horus.bap.paymentsbff.domain.model.PaymentToConfirm p) {
            return new PaymentToConfirmDto(p.paymentId(), readBackType(p.type()), p.channelType(), p.fromAccountId(), p.toAccountId(),
                    p.payeeNameMasked(), p.payeeId(), MoneyDto.of(p.amount()), p.createdAt(), p.confirmBy(), p.state());
        }
    }

    record HeldPaymentList(List<HeldPaymentDto> data, List<PaymentToConfirmDto> toConfirm) {
        static HeldPaymentList of(com.horus.bap.paymentsbff.domain.model.PaymentsForCustomer p) {
            return new HeldPaymentList(p.held().stream().map(HeldPaymentDto::of).toList(),
                    p.toConfirm().stream().map(PaymentToConfirmDto::of).toList());
        }
    }

    /** Present only while the payment waits for the answer to the repeat warning (#303, screens 20 and 21). */
    record Duplicate(Earlier earlier) {
        static Duplicate of(PaymentStatus.EarlierPayment e) {
            return new Duplicate(new Earlier(e.payeeNameMasked(), MoneyDto.of(e.amount()), e.createdAt()));
        }
    }

    record Earlier(String payeeNameMasked, MoneyDto amount, Instant createdAt) {
    }

    /** What a PENDING_AUTH payment asks of the customer (#301). SIGNING shows the amount and payee of this same status; the reason is never sent. */
    record Authentication(String kind) {
    }
}
