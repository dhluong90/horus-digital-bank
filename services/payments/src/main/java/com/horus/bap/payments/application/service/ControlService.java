package com.horus.bap.payments.application.service;

import com.horus.bap.payments.application.port.in.ControlUseCase;
import com.horus.bap.payments.application.port.out.ControlStore;
import com.horus.bap.payments.application.port.out.EventPublisher;
import com.horus.bap.payments.domain.model.BlockNames;
import com.horus.bap.payments.domain.model.BlockStatus;
import com.horus.bap.payments.domain.model.ControlAuditEntry;
import com.horus.bap.payments.domain.model.ControlEvaluation;
import com.horus.bap.payments.domain.model.ControlKind;
import com.horus.bap.payments.domain.model.PaymentBlock;
import com.horus.bap.payments.domain.model.PaymentControl;
import java.time.Clock;
import java.time.Instant;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Set;
import java.util.Map;
import java.util.function.Supplier;

/**
 * Kill switch and operator block lifecycle with automatic lapsing and full audit (W19). A block on a payment type is saved, checked and
 * shown under the name orders are sent under ({@link SwitchTypes}, #650), also when an earlier release stored it under another name.
 */
public class ControlService implements ControlUseCase {

    private final ControlStore store;
    private final EventPublisher events;
    private final Clock clock;
    private final Supplier<String> ids;
    private final SwitchTypes types;

    public ControlService(ControlStore store, EventPublisher events, Clock clock, Supplier<String> ids, SwitchTypes types) {
        this.store = store;
        this.events = events;
        this.clock = clock;
        this.ids = ids;
        this.types = types;
    }

    @Override
    public ControlEvaluation evaluate(String tenantId, String partyId, String paymentType, String correlationId) {
        Instant now = clock.instant();
        sweepLapsed(tenantId, now, correlationId);
        PaymentControl control = store.findControl(tenantId, partyId)
            .orElseGet(() -> PaymentControl.empty(tenantId, partyId));
        List<PaymentBlock> active = store.findEffectiveCandidateBlocks(tenantId, partyId).stream()
            .filter(b -> b.isEffectiveAt(now) && types.covers(b, partyId, paymentType))
            .map(types::named)
            .toList();

        boolean blocked = !active.isEmpty();
        boolean allowed = !control.killSwitch() && !blocked;
        String reasonCode = null;
        String reasonMessage = null;
        if (control.killSwitch()) {
            reasonCode = "DIGITAL_PAYMENTS_FROZEN";
            reasonMessage = control.killSwitchReason() != null
                ? control.killSwitchReason()
                : "Digital payments are frozen by customer kill switch.";
        } else if (blocked) {
            reasonCode = "PAYMENT_BLOCKED";
            reasonMessage = active.getFirst().reason();
        }
        return new ControlEvaluation(
            partyId,
            control.killSwitch(),
            control.killSwitchReason(),
            control.killSwitchActivatedAt(),
            blocked,
            allowed,
            reasonCode,
            reasonMessage,
            active,
            control.version(),
            control.updatedAt()
        );
    }

    @Override
    public PaymentControl setKillSwitch(SetKillSwitch c) {
        Instant now = clock.instant();
        PaymentControl existing = store.findControlForUpdate(c.tenantId(), c.partyId())
            .orElseGet(() -> PaymentControl.empty(c.tenantId(), c.partyId()));
        if (existing.version() != c.expectedVersion()) {
            throw new ControlVersionConflict(
                "Expected control version " + c.expectedVersion() + " but found " + existing.version());
        }
        PaymentControl updated = existing.withKillSwitch(c.killSwitch(), c.reason(), now);
        if (!store.upsertControl(updated, c.expectedVersion())) {
            throw new ControlVersionConflict("Payment control version changed concurrently");
        }

        String action = c.killSwitch() ? "KILL_SWITCH_ACTIVATED" : "KILL_SWITCH_LIFTED";
        String eventType = c.killSwitch()
            ? "payments.control.kill-switch-activated.v1"
            : "payments.control.kill-switch-lifted.v1";
        audit(c.tenantId(), ControlKind.KILL_SWITCH, c.partyId(), c.partyId(), action, c.actor(), c.reason(), now);
        events.controlChanged(eventType, c.tenantId(), c.partyId(), c.correlationId(), killSwitchPayload(updated, c.actor()));
        return updated;
    }

    @Override
    public PaymentBlock createBlock(CreateBlock c) {
        boolean everyType = c.paymentType() == null || c.paymentType().isBlank();
        if (!everyType) {
            types.requireSent(c.paymentType());
        }
        Instant now = store.now();
        Instant expiresAt = c.expiresAt() != null ? c.expiresAt() : now.plusSeconds(c.lapseAfterSeconds());
        String blockId = "blk_" + ids.get();
        PaymentBlock block = PaymentBlock.create(
            c.tenantId(), blockId, c.partyId(), everyType ? null : types.canonical(c.paymentType()), c.reason(), c.actor(), now, expiresAt)
            .withNames(new BlockNames(c.partyNameMasked(), c.actorName(), null, null));
        store.insertBlock(block);
        audit(c.tenantId(), ControlKind.OPERATOR_BLOCK, blockId, block.partyId(), "BLOCK_CREATED", c.actor(), c.reason(), now);
        events.controlChanged("payments.control.block-created.v1", c.tenantId(), blockId, c.correlationId(), blockPayload(block));
        return block;
    }

    @Override
    public PaymentBlock blockCustomer(CreateBlock c) {
        if (c.partyId() == null || c.partyId().isBlank()) {
            throw new IllegalArgumentException("a customer block needs a customer");
        }
        String type = c.paymentType() == null || c.paymentType().isBlank() ? null : types.canonical(c.paymentType());
        store.lockBlocksOf(c.tenantId(), c.partyId());
        Instant now = clock.instant();
        if (store.findEffectiveCandidateBlocks(c.tenantId(), c.partyId()).stream().map(types::named)
                .anyMatch(b -> b.alreadyStops(c.partyId(), type, now))) {
            throw new BlockAlreadyInForce();
        }
        return createBlock(c);
    }

    @Override
    public PaymentBlock approveBlock(ApproveBlock c) {
        Instant now = clock.instant();
        PaymentBlock block = store.findBlockForUpdate(c.tenantId(), c.blockId()).map(types::named)
            .orElseThrow(() -> new BlockNotFound(c.blockId()));
        if (block.version() != c.expectedVersion()) {
            throw new ControlVersionConflict(
                "Expected block version " + c.expectedVersion() + " but found " + block.version());
        }
        if (block.hasLapsedAt(now)) {
            throw new BlockStateConflict("Payment block " + c.blockId() + " has already lapsed");
        }
        if (block.status() != BlockStatus.PENDING_APPROVAL) {
            throw new BlockStateConflict("Payment block " + c.blockId() + " is " + block.status());
        }
        if (block.paymentType() != null) {
            types.requireSent(block.paymentType());
        }
        if (block.createdBy().equals(c.actor())) {
            throw new FourEyesViolation("Block approver must differ from creator");
        }
        PaymentBlock approved = block.approve(c.actor(), c.actorName(), now);
        if (!store.updateBlock(approved, block.version())) {
            throw new ControlVersionConflict("Payment block version changed concurrently");
        }
        audit(c.tenantId(), ControlKind.OPERATOR_BLOCK, approved.blockId(), approved.partyId(),
            "BLOCK_APPROVED", c.actor(), approved.reason(), now);
        events.controlChanged("payments.control.block-approved.v1", c.tenantId(), approved.blockId(),
            c.correlationId(), blockPayload(approved));
        return approved;
    }

    @Override
    public PaymentBlock liftBlock(LiftBlock c) {
        Instant now = clock.instant();
        PaymentBlock block = store.findBlockForUpdate(c.tenantId(), c.blockId()).map(types::named)
            .orElseThrow(() -> new BlockNotFound(c.blockId()));
        if (block.version() != c.expectedVersion()) {
            throw new ControlVersionConflict(
                "Expected block version " + c.expectedVersion() + " but found " + block.version());
        }
        if (block.hasLapsedAt(now)) {
            throw new BlockStateConflict("Payment block " + c.blockId() + " has already lapsed");
        }
        if (block.status() != BlockStatus.PENDING_APPROVAL && block.status() != BlockStatus.APPROVED) {
            throw new BlockStateConflict("Payment block " + c.blockId() + " is already " + block.status());
        }
        PaymentBlock lifted = block.lift(c.actor(), c.actorName(), c.reason(), now);
        if (!store.updateBlock(lifted, block.version())) {
            throw new ControlVersionConflict("Payment block version changed concurrently");
        }
        audit(c.tenantId(), ControlKind.OPERATOR_BLOCK, lifted.blockId(), lifted.partyId(),
            "BLOCK_LIFTED", c.actor(), lifted.liftedReason(), now);
        events.controlChanged("payments.control.block-lifted.v1", c.tenantId(), lifted.blockId(),
            c.correlationId(), blockPayload(lifted));
        return lifted;
    }

    @Override
    public PaymentBlock getBlock(String tenantId, String blockId) {
        sweepLapsed(tenantId, clock.instant(), null);
        return store.findBlock(tenantId, blockId).map(types::named).orElseThrow(() -> new BlockNotFound(blockId));
    }

    @Override
    public List<PaymentBlock> listBlocks(String tenantId, String partyId) {
        sweepLapsed(tenantId, clock.instant(), null);
        return store.listBlocks(tenantId, partyId).stream().map(types::named).toList();
    }

    @Override
    public Set<String> namesOf(String paymentType) {
        return types.names(paymentType);
    }

    @Override
    public List<ControlAuditEntry> listAudit(String tenantId, String partyId, int limit) {
        return store.listAudit(tenantId, partyId, limit);
    }

    private void sweepLapsed(String tenantId, Instant now, String correlationId) {
        for (PaymentBlock candidate : store.findLapsingBlocksForUpdate(tenantId, now)) {
            if (!candidate.hasLapsedAt(now)) {
                continue;
            }
            PaymentBlock lapsed = types.named(candidate).lapse();
            if (store.updateBlock(lapsed, candidate.version())) {
                audit(tenantId, ControlKind.OPERATOR_BLOCK, lapsed.blockId(), lapsed.partyId(),
                    "BLOCK_LAPSED", "system:lapse-sweep", lapsed.reason(), now);
                events.controlChanged("payments.control.block-lapsed.v1", tenantId, lapsed.blockId(),
                    correlationId, blockPayload(lapsed));
            }
        }
    }

    private void audit(String tenantId, ControlKind kind, String subjectId, String partyId,
                       String action, String actor, String reason, Instant occurredAt) {
        String auditId = "aud_" + ids.get();
        store.insertAudit(new ControlAuditEntry(tenantId, auditId, kind, subjectId, partyId, action, actor, reason, occurredAt));
    }

    private static Map<String, Object> killSwitchPayload(PaymentControl control, String actor) {
        Map<String, Object> data = new LinkedHashMap<>();
        data.put("controlKind", ControlKind.KILL_SWITCH.name());
        data.put("partyId", control.partyId());
        data.put("killSwitch", control.killSwitch());
        if (control.killSwitchReason() != null) {
            data.put("reason", control.killSwitchReason());
        }
        data.put("actor", actor);
        data.put("version", control.version());
        data.put("updatedAt", control.updatedAt().toString());
        return data;
    }

    private static Map<String, Object> blockPayload(PaymentBlock b) {
        Map<String, Object> data = new LinkedHashMap<>();
        data.put("controlKind", ControlKind.OPERATOR_BLOCK.name());
        data.put("blockId", b.blockId());
        if (b.partyId() != null) {
            data.put("partyId", b.partyId());
        }
        if (b.paymentType() != null) {
            data.put("paymentType", b.paymentType());
        }
        data.put("status", b.status().name());
        data.put("reason", b.reason());
        data.put("createdBy", b.createdBy());
        data.put("createdAt", b.createdAt().toString());
        data.put("expiresAt", b.expiresAt().toString());
        if (b.approvedBy() != null) {
            data.put("approvedBy", b.approvedBy());
        }
        if (b.liftedBy() != null) {
            data.put("liftedBy", b.liftedBy());
        }
        data.put("version", b.version());
        return data;
    }
}
