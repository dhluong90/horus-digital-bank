package com.horus.bap.payments.adapter.in.web;

import com.fasterxml.jackson.annotation.JsonAnySetter;
import com.fasterxml.jackson.annotation.JsonInclude;
import com.horus.bap.commons.money.Money;
import com.horus.bap.payments.application.port.in.KillSwitchUseCase.TypeState;
import com.horus.bap.payments.application.port.in.LimitUseCase.ReleaseResult;
import com.horus.bap.payments.application.port.in.LimitUseCase.ReservationView;
import com.horus.bap.payments.application.port.in.OrderUseCase.Created;
import com.horus.bap.payments.domain.model.AppliedLimits;
import com.horus.bap.payments.domain.model.BankLimitCap;
import com.horus.bap.payments.domain.model.KillSwitchChange;
import com.horus.bap.payments.domain.model.TypeKillSwitch;
import com.horus.bap.payments.domain.model.BankLimitChange;
import com.horus.bap.payments.domain.model.Biller;
import com.horus.bap.payments.domain.model.ControlAuditEntry;
import com.horus.bap.payments.domain.model.ControlEvaluation;
import com.horus.bap.payments.domain.model.FastParticipant;
import com.horus.bap.payments.domain.model.LimitCounter;
import com.horus.bap.payments.domain.model.LimitReservation;
import com.horus.bap.payments.domain.model.PaymentBlock;
import com.horus.bap.payments.domain.model.PaymentControl;
import com.horus.bap.payments.domain.model.PaymentOrder;
import com.horus.bap.payments.domain.model.ProxyLookup;
import java.time.Instant;
import java.time.LocalDate;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.function.Function;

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

    record AuthoriseOrder(String authorisationRef, String authMethod) {
    }

    record OrderDto(String paymentId, String status, String paymentType, String partyId, String debtorAccountId,
                    String creditorAccountId, MoneyDto instructedAmount, MoneyDto projectedDailyTotal, String remittanceInformation,
                    String holdId, String journalId, String reasonCode, String reasonMessage, String uetr, Instant createdAt,
                    Instant completedAt, Instant authorisedAt, String authorisationRef, String authMethod) {
        static OrderDto of(Created c) {
            PaymentOrder o = c.order();
            return new OrderDto(o.paymentId(), o.status().name(), o.paymentType(), o.partyId(), o.debtorAccountId(),
                    o.creditorAccountId(), MoneyDto.of(o.amount()), MoneyDto.of(c.projectedDailyTotal()), o.remittanceInformation(),
                    o.holdId(), o.journalId(), o.reasonCode(), o.reasonMessage(), o.uetr(), o.createdAt(), o.completedAt(),
                    o.authorisedAt(), o.authorisationRef(), o.authMethod());
        }
    }

    record UpdateKillSwitchRequest(Boolean killSwitch, String reason) {
    }

    record EvaluateControlRequest(String paymentType) {
    }

    /** {@code unknown} holds what the contract does not name, so that it is refused and not dropped. */
    record CreateBlockRequest(String partyId, String paymentType, String reason, Long lapseAfterSeconds, Instant expiresAt,
                              @JsonAnySetter Map<String, Object> unknown) {
    }

    /** No customer here: the path names the customer. */
    record BlockCustomerRequest(String paymentType, String reason, Long lapseAfterSeconds, @JsonAnySetter Map<String, Object> unknown) {
    }

    record BlockCustomerDto(String partyId, String nameMasked) {
    }

    record LiftBlockRequest(String reason) {
    }

    /**
     * @param paymentType the first name of the blocked type that the contract lists; null when it lists none (#650, D-144)
     * @param orderPaymentType the name orders of the blocked type are sent under; null only for a block on every type
     */
    record BlockDto(String blockId, String partyId, String paymentType, String orderPaymentType, String status, String reason,
                    String createdBy, Instant createdAt, Instant expiresAt, String approvedBy, Instant approvedAt,
                    String liftedBy, Instant liftedAt, String liftedReason, long version, String partyNameMasked,
                    String createdByName, String approvedByName, String liftedByName) {
        /** The closed list {@code PaymentType} of the contract. Which of them names a type comes from the configured names. */
        static final Set<String> LISTED = Set.of("INTERNAL_TRANSFER", "OWN_TRANSFER", "SG_INTERNAL_OWN", "SG_INTERNAL_THIRD_PARTY", "SG_P2P",
            "SG_FAST", "SG_BILL", "BILL_PAYMENT");

        static BlockDto of(PaymentBlock b, Function<String, Set<String>> namesOf) {
            String listed = b.paymentType() == null ? null
                : namesOf.apply(b.paymentType()).stream().filter(LISTED::contains).findFirst().orElse(null);
            return new BlockDto(b.blockId(), b.partyId(), listed, b.paymentType(), b.status().name(), b.reason(),
                b.createdBy(), b.createdAt(), b.expiresAt(), b.approvedBy(), b.approvedAt(),
                b.liftedBy(), b.liftedAt(), b.liftedReason(), b.version(), b.names().partyMasked(),
                b.names().createdBy(), b.names().approvedBy(), b.names().liftedBy());
        }

        /** For a caller who is not an operator: what the block stops and until when. The two fields the contract requires stay, empty. */
        BlockDto withoutStaff() {
            return new BlockDto(blockId, partyId, paymentType, orderPaymentType, status, "", "", createdAt, expiresAt, null, approvedAt,
                null, liftedAt, null, version, null, null, null, null);
        }
    }

    record BlockListDto(List<BlockDto> data) {
    }

    record ProposeBankLimitChangeRequest(String limitType, String channel, MoneyDto dailyLimit, MoneyDto perPaymentLimit,
                                         String reason) {
    }

    record RejectBankLimitChangeRequest(String reason) {
    }

    record BankLimitChangeDto(String changeId, String limitType, String channel, MoneyDto dailyLimit,
                              MoneyDto perPaymentLimit, String status, String reason, String proposedBy, Instant proposedAt,
                              String decidedBy, Instant decidedAt, String decisionReason, long version) {
        static BankLimitChangeDto of(BankLimitChange c) {
            return new BankLimitChangeDto(c.changeId(), c.limitType(), c.channel(), MoneyDto.of(c.dailyLimit()),
                MoneyDto.of(c.perPaymentLimit()), c.status().name(), c.reason(), c.proposedBy(), c.proposedAt(),
                c.decidedBy(), c.decidedAt(), c.decisionReason(), c.version());
        }
    }

    record BankLimitChangeListDto(List<BankLimitChangeDto> data) {
    }

    record BankLimitCapDto(String limitType, String channel, MoneyDto dailyLimit, MoneyDto perPaymentLimit, String changeId,
                           String approvedBy, Instant approvedAt) {
        static BankLimitCapDto of(BankLimitCap c) {
            return new BankLimitCapDto(c.limitType(), c.channel(), MoneyDto.of(c.dailyLimit()),
                MoneyDto.of(c.perPaymentLimit()), c.changeId(), c.approvedBy(), c.approvedAt());
        }
    }

    record BankLimitCapListDto(List<BankLimitCapDto> data) {
    }

    record ProposeKillSwitchChangeRequest(String paymentType, Boolean killSwitch, String reason) {
    }

    record RejectKillSwitchChangeRequest(String reason) {
    }

    record KillSwitchChangeDto(String changeId, String paymentType, boolean killSwitch, String status, String reason,
                               String proposedBy, Instant proposedAt, String decidedBy, Instant decidedAt,
                               String decisionReason, long version, List<String> liftsChangeIds) {
        static KillSwitchChangeDto of(KillSwitchChange c) {
            return new KillSwitchChangeDto(c.changeId(), c.paymentType(), c.switchOff(), c.status().name(), c.reason(),
                c.proposedBy(), c.proposedAt(), c.decidedBy(), c.decidedAt(), c.decisionReason(), c.version(),
                c.switchOff() ? null : c.lifts());
        }
    }

    record KillSwitchChangeListDto(List<KillSwitchChangeDto> data) {
    }

    record TypeKillSwitchDto(String paymentType, boolean killSwitch, String reason, String changeId, String proposedBy,
                             String approvedBy, Instant approvedAt, List<KillSwitchStopDto> stops) {
        static TypeKillSwitchDto of(TypeState state) {
            TypeKillSwitch k = state.current();
            return new TypeKillSwitchDto(k.paymentType(), k.switchOff(), k.reason(), k.changeId(), k.proposedBy(),
                k.approvedBy(), k.approvedAt(), state.stops().stream().map(KillSwitchStopDto::of).toList());
        }
    }

    record KillSwitchStopDto(String changeId, String reason, String proposedBy, String approvedBy, Instant approvedAt) {
        static KillSwitchStopDto of(TypeKillSwitch k) {
            return new KillSwitchStopDto(k.changeId(), k.reason(), k.proposedBy(), k.approvedBy(), k.approvedAt());
        }
    }

    record ReplacedSwitchDto(String changeId, String paymentType, boolean killSwitch, String reason, String proposedBy,
                             String approvedBy, Instant approvedAt) {
        static ReplacedSwitchDto of(TypeKillSwitch k) {
            return new ReplacedSwitchDto(k.changeId(), k.paymentType(), k.switchOff(), k.reason(), k.proposedBy(), k.approvedBy(),
                k.approvedAt());
        }
    }

    record TypeKillSwitchListDto(List<TypeKillSwitchDto> data, List<String> paymentTypes) {
    }

    record ControlsDto(String partyId, boolean killSwitch, String killSwitchReason, Instant killSwitchActivatedAt,
                       boolean blocked, boolean allowed, String reasonCode, String reasonMessage,
                       List<BlockDto> activeBlocks, long version, Instant updatedAt) {
        static ControlsDto of(ControlEvaluation e, Function<String, Set<String>> namesOf) {
            return new ControlsDto(e.partyId(), e.killSwitch(), e.killSwitchReason(), e.killSwitchActivatedAt(),
                e.blocked(), e.allowed(), e.reasonCode(), e.reasonMessage(),
                e.activeBlocks().stream().map(b -> BlockDto.of(b, namesOf).withoutStaff()).toList(), e.version(), e.updatedAt());
        }

        static ControlsDto fromControl(PaymentControl c, ControlEvaluation eval, Function<String, Set<String>> namesOf) {
            return new ControlsDto(c.partyId(), c.killSwitch(), c.killSwitchReason(), c.killSwitchActivatedAt(),
                eval.blocked(), eval.allowed(), eval.reasonCode(), eval.reasonMessage(),
                eval.activeBlocks().stream().map(b -> BlockDto.of(b, namesOf).withoutStaff()).toList(), c.version(), c.updatedAt());
        }
    }

    record ControlAuditDto(String auditId, String controlKind, String subjectId, String partyId,
                           String action, String actor, String reason, Instant occurredAt,
                           List<ReplacedSwitchDto> replacedSwitches) {
        static ControlAuditDto of(ControlAuditEntry a) {
            return new ControlAuditDto(a.auditId(), a.controlKind().name(), a.subjectId(), a.partyId(),
                a.action(), a.actor(), a.reason(), a.occurredAt(),
                a.replacedSwitches().isEmpty() ? null : a.replacedSwitches().stream().map(ReplacedSwitchDto::of).toList());
        }
    }

    record ControlAuditListDto(List<ControlAuditDto> data) {
    }

    record ReserveLimitRequest(String partyId, String limitType, MoneyDto amount, MoneyDto limit, String paymentId,
                               LocalDate businessDate, String reservationKey, Long ttlSeconds, Instant expiresAt, String channel) {
    }

    record ReleaseLimitByKeyRequest(String reservationKey) {
    }

    record LimitReservationDto(String reservationId, String reservationKey, String paymentId, String partyId,
                               String limitType, LocalDate businessDate, MoneyDto amount, MoneyDto limit,
                               MoneyDto reservedTotal, String status, Instant expiresAt, Instant createdAt,
                               Instant releasedAt) {
        static LimitReservationDto of(ReservationView v) {
            LimitReservation r = v.reservation();
            return new LimitReservationDto(
                r.reservationId(), r.reservationKey(), r.paymentId(), r.partyId(), r.limitType(),
                r.businessDate(), MoneyDto.of(r.amount()), MoneyDto.of(r.limit()),
                MoneyDto.of(v.reservedTotal()), r.status().name(), r.expiresAt(), r.createdAt(), r.releasedAt());
        }
    }

    record ReleaseLimitDto(String reservationKey, String reservationId, String status, MoneyDto reservedTotal) {
        static ReleaseLimitDto of(ReleaseResult r) {
            return new ReleaseLimitDto(r.reservationKey(), r.reservationId(), r.status(),
                r.reservedTotal() == null ? null : MoneyDto.of(r.reservedTotal()));
        }
    }

    record LimitCounterDto(String partyId, String limitType, LocalDate businessDate, MoneyDto reservedTotal, Instant updatedAt,
                           AppliedLimitsDto limits) {
        static LimitCounterDto of(LimitCounter c, AppliedLimits l) {
            return new LimitCounterDto(c.partyId(), c.limitType(), c.businessDate(), MoneyDto.of(c.reserved()), c.updatedAt(),
                new AppliedLimitsDto(orNull(l.bankDaily()), orNull(l.bankPerPayment()), orNull(l.customerDaily())));
        }

        private static MoneyDto orNull(Money m) {
            return m == null ? null : MoneyDto.of(m);
        }
    }

    /** What applies on top of the rule set's limit; a field is left out when nothing is set. */
    @JsonInclude(JsonInclude.Include.NON_NULL)
    record AppliedLimitsDto(MoneyDto bankDaily, MoneyDto bankPerPayment, MoneyDto customerDaily) {
    }

    /** Both modes of {@code createProxyLookup}: resolve mode has {@code method}, record mode does not. */
    record CreateProxyLookupRequest(String lookupId, String partyId, String proxyType, String proxyValue,
                                    String bankCode, String accountNumber, String payeeNameMasked,
                                    Boolean onUs, Long ttlSeconds, Instant expiresAt,
                                    String method, String value, String qrPayload) {

        boolean resolveMode() {
            return method != null || value != null || qrPayload != null;
        }

        /** True when any field that resolve mode refuses is present. */
        boolean hasRecordModeFields() {
            return lookupId != null || proxyType != null || proxyValue != null || bankCode != null || accountNumber != null
                || payeeNameMasked != null || onUs != null || ttlSeconds != null || expiresAt != null;
        }
    }

    /**
     * A proxy lookup as the API shows it. A resolve-mode lookup (it has {@code method}) masks the proxy value and never carries the
     * creditor's bank code or account number: the destination stays in {@code payments}, bound to {@code lookupId} (#292).
     */
    record ProxyLookupDto(String lookupId, String partyId, String method, String proxyType, String proxyValue,
                          String bankCode, String accountNumber, String payeeNameMasked,
                          boolean onUs, String status, Instant expiresAt, Instant createdAt, Instant confirmedAt,
                          QrDetailsDto qr, Boolean renewable) {
        static ProxyLookupDto of(ProxyLookup l) {
            return of(l, null);
        }

        /** {@code renewable} is for the bank's own services; null leaves it out. */
        static ProxyLookupDto of(ProxyLookup l, Boolean renewable) {
            boolean resolved = !l.isRecordMode();
            return new ProxyLookupDto(
                l.lookupId(), l.partyId(), l.method(), l.proxyType(), resolved ? l.maskedProxyValue() : l.proxyValue(),
                resolved ? null : l.bankCode(), resolved ? null : l.accountNumber(), l.payeeNameMasked(),
                l.onUs(), l.status().name(), l.expiresAt(), l.createdAt(), l.confirmedAt(), QrDetailsDto.of(l.qr()), renewable);
        }
    }

    /** What a scanned QR fixed (#293); the merchant name is a display fact, never a name check. */
    record QrDetailsDto(String resolvedMethod, String merchantName, MoneyDto amount, String reference, boolean amountEditable) {
        static QrDetailsDto of(com.horus.bap.payments.domain.model.QrFacts q) {
            return q == null ? null : new QrDetailsDto(q.resolvedMethod(), q.merchantName(),
                q.amount() == null ? null : MoneyDto.of(q.amount()), q.reference(), q.amountEditable());
        }
    }

    record FastParticipantDto(String bankCode, String bankName, String bic, String accountFormatRegex,
                              int minLength, int maxLength, boolean active) {
        static FastParticipantDto of(FastParticipant p) {
            return new FastParticipantDto(
                p.bankCode(), p.bankName(), p.bic(), p.accountFormatRegex(),
                p.minLength(), p.maxLength(), p.active());
        }
    }

    record FastParticipantListDto(List<FastParticipantDto> data) {
    }

    record BillerDto(String billerCode, String billerName, String settlementMode, String settlementAccountId,
                     String settlementBankCode, String referenceRegex, String status, String kind, String referenceCheck) {
        static BillerDto of(Biller b) {
            return new BillerDto(
                b.billerCode(), b.billerName(), b.settlementMode().name(), b.settlementAccountId(),
                b.settlementBankCode(), b.referenceRegex(), b.status().name(), b.kind(), b.referenceCheck());
        }
    }

    record BillerReferenceDto(String reference) {
        /** A card number or a loan reference: never printed. */
        @Override
        public String toString() {
            return "BillerReferenceDto[reference=****]";
        }
    }

    record MoneyFigureDto(String currency, long amountMinor) {
        static MoneyFigureDto of(Money m) {
            return m == null ? null : new MoneyFigureDto(m.currency().getCurrencyCode(), m.minorUnits());
        }
    }

    /** The figures the processor returned; a figure it did not return is absent, and the owner's id is never passed on. */
    record BillerFiguresDto(String billerCode, String kind, MoneyFigureDto statementBalance, MoneyFigureDto minimumDue,
                            MoneyFigureDto instalment, java.time.LocalDate dueDate) {
        static BillerFiguresDto of(com.horus.bap.payments.domain.model.BillerFigures f) {
            return new BillerFiguresDto(f.billerCode(), f.kind(), MoneyFigureDto.of(f.statementBalance()), MoneyFigureDto.of(f.minimumDue()),
                MoneyFigureDto.of(f.instalment()), f.dueDate());
        }
    }

    record BillerListDto(List<BillerDto> data) {
    }
}
