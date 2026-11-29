package com.horus.bap.payments.adapter.in.web;

import com.horus.bap.commons.money.Money;
import com.horus.bap.payments.application.port.in.OrderUseCase.Created;
import com.horus.bap.payments.domain.model.ControlAuditEntry;
import com.horus.bap.payments.domain.model.ControlEvaluation;
import com.horus.bap.payments.domain.model.PaymentBlock;
import com.horus.bap.payments.domain.model.PaymentControl;
import com.horus.bap.payments.domain.model.PaymentOrder;
import java.time.Instant;
import java.util.List;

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

    record UpdateKillSwitchRequest(Boolean killSwitch, String reason) {
    }

    record EvaluateControlRequest(String paymentType) {
    }

    record CreateBlockRequest(String partyId, String paymentType, String reason, Long lapseAfterSeconds, Instant expiresAt) {
    }

    record LiftBlockRequest(String reason) {
    }

    record BlockDto(String blockId, String partyId, String paymentType, String status, String reason,
                    String createdBy, Instant createdAt, Instant expiresAt, String approvedBy, Instant approvedAt,
                    String liftedBy, Instant liftedAt, String liftedReason, long version) {
        static BlockDto of(PaymentBlock b) {
            return new BlockDto(b.blockId(), b.partyId(), b.paymentType(), b.status().name(), b.reason(),
                b.createdBy(), b.createdAt(), b.expiresAt(), b.approvedBy(), b.approvedAt(),
                b.liftedBy(), b.liftedAt(), b.liftedReason(), b.version());
        }
    }

    record BlockListDto(List<BlockDto> data) {
    }

    record ControlsDto(String partyId, boolean killSwitch, String killSwitchReason, Instant killSwitchActivatedAt,
                       boolean blocked, boolean allowed, String reasonCode, String reasonMessage,
                       List<BlockDto> activeBlocks, long version, Instant updatedAt) {
        static ControlsDto of(ControlEvaluation e) {
            return new ControlsDto(e.partyId(), e.killSwitch(), e.killSwitchReason(), e.killSwitchActivatedAt(),
                e.blocked(), e.allowed(), e.reasonCode(), e.reasonMessage(),
                e.activeBlocks().stream().map(BlockDto::of).toList(), e.version(), e.updatedAt());
        }

        static ControlsDto fromControl(PaymentControl c, ControlEvaluation eval) {
            return new ControlsDto(c.partyId(), c.killSwitch(), c.killSwitchReason(), c.killSwitchActivatedAt(),
                eval.blocked(), eval.allowed(), eval.reasonCode(), eval.reasonMessage(),
                eval.activeBlocks().stream().map(BlockDto::of).toList(), c.version(), c.updatedAt());
        }
    }

    record ControlAuditDto(String auditId, String controlKind, String subjectId, String partyId,
                           String action, String actor, String reason, Instant occurredAt) {
        static ControlAuditDto of(ControlAuditEntry a) {
            return new ControlAuditDto(a.auditId(), a.controlKind().name(), a.subjectId(), a.partyId(),
                a.action(), a.actor(), a.reason(), a.occurredAt());
        }
    }

    record ControlAuditListDto(List<ControlAuditDto> data) {
    }
}
