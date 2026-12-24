package com.horus.bap.payments.application.service;

import com.horus.bap.payments.application.port.in.BankLimitUseCase;
import com.horus.bap.payments.application.port.out.BankLimitStore;
import com.horus.bap.payments.application.port.out.ControlStore;
import com.horus.bap.payments.application.port.out.EventPublisher;
import com.horus.bap.payments.domain.model.BankLimitCap;
import com.horus.bap.payments.domain.model.BankLimitChange;
import com.horus.bap.payments.domain.model.BankLimitChangeStatus;
import com.horus.bap.payments.domain.model.ControlAuditEntry;
import com.horus.bap.payments.domain.model.ControlKind;
import java.time.Clock;
import java.time.Instant;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.function.Supplier;

/**
 * Maker-checker over the bank's caps (#299): one operator proposes, a different operator approves or rejects. Each step
 * writes an audit row and an outbox event in the transaction of the change; an approved cap is read by the next payment.
 */
public class BankLimitService implements BankLimitUseCase {

    private final BankLimitStore store;
    private final ControlStore audit;
    private final EventPublisher events;
    private final Clock clock;
    private final Supplier<String> ids;

    private final LimitChannels channels;
    private final LimitTypes types;

    public BankLimitService(BankLimitStore store, ControlStore audit, EventPublisher events, Clock clock, Supplier<String> ids,
                            LimitChannels channels, LimitTypes types) {
        this.types = types;
        this.channels = channels;
        this.store = store;
        this.audit = audit;
        this.events = events;
        this.clock = clock;
        this.ids = ids;
    }

    @Override
    public BankLimitChange propose(Propose c) {
        Instant now = clock.instant();
        BankLimitChange change = BankLimitChange.propose(c.tenantId(), "bcc_" + ids.get(), types.canonical(c.limitType()), channels.requireKnown(c.channel()),
            c.dailyLimit(), c.perPaymentLimit(), c.reason(), c.actor(), now);
        store.insertChange(change);
        record(change, "BANK_LIMIT_PROPOSED", c.actor(), change.reason(), now);
        events.controlChanged("payments.control.limit-cap-proposed.v1", c.tenantId(), change.changeId(), c.correlationId(),
            payload(change, c.actor()));
        return change;
    }

    @Override
    public BankLimitChange approve(Approve c) {
        Instant now = clock.instant();
        BankLimitChange change = lockPending(c.tenantId(), c.changeId(), c.expectedVersion());
        BankLimitChange approved = decide(change, c.actor(), () -> change.approve(c.actor(), now));
        if (!store.updateChange(approved, change.version())) {
            throw new ControlVersionConflict("Bank limit change version changed concurrently");
        }
        // One cap per limit type and channel: what an earlier release stored under another name of the type is replaced, not kept beside it.
        String limitType = types.canonical(approved.limitType());
        store.removeCaps(approved.tenantId(), types.names(limitType), approved.channel());
        store.upsertCap(new BankLimitCap(approved.tenantId(), limitType, approved.channel(),
            approved.dailyLimit(), approved.perPaymentLimit(), approved.changeId(), c.actor(), now));
        record(approved, "BANK_LIMIT_APPROVED", c.actor(), approved.reason(), now);
        events.controlChanged("payments.control.limit-cap-approved.v1", c.tenantId(), approved.changeId(), c.correlationId(),
            payload(approved, c.actor()));
        return approved;
    }

    @Override
    public BankLimitChange reject(Reject c) {
        Instant now = clock.instant();
        if (c.reason() == null || c.reason().isBlank()) {
            throw new IllegalArgumentException("reason is required");
        }
        BankLimitChange change = lockPending(c.tenantId(), c.changeId(), c.expectedVersion());
        BankLimitChange rejected = decide(change, c.actor(), () -> change.reject(c.actor(), c.reason(), now));
        if (!store.updateChange(rejected, change.version())) {
            throw new ControlVersionConflict("Bank limit change version changed concurrently");
        }
        record(rejected, "BANK_LIMIT_REJECTED", c.actor(), rejected.decisionReason(), now);
        events.controlChanged("payments.control.limit-cap-rejected.v1", c.tenantId(), rejected.changeId(), c.correlationId(),
            payload(rejected, c.actor()));
        return rejected;
    }

    @Override
    public BankLimitChange get(String tenantId, String changeId) {
        return store.findChange(tenantId, changeId).orElseThrow(() -> new BankLimitChangeNotFound(changeId));
    }

    @Override
    public List<BankLimitChange> list(String tenantId, BankLimitChangeStatus status) {
        return store.listChanges(tenantId, status);
    }

    @Override
    public List<BankLimitCap> caps(String tenantId) {
        return store.listCaps(tenantId);
    }

    private BankLimitChange lockPending(String tenantId, String changeId, long expectedVersion) {
        BankLimitChange change = store.findChangeForUpdate(tenantId, changeId)
            .orElseThrow(() -> new BankLimitChangeNotFound(changeId));
        if (change.version() != expectedVersion) {
            throw new ControlVersionConflict("Expected change version " + expectedVersion + " but found " + change.version());
        }
        if (!change.isPending()) {
            throw new BankLimitChangeStateConflict("Bank limit change " + changeId + " is already " + change.status());
        }
        return change;
    }

    private static BankLimitChange decide(BankLimitChange change, String actor, Supplier<BankLimitChange> decision) {
        if (change.proposedBy().equals(actor)) {
            throw new FourEyesViolation("The operator who proposed a limit change cannot decide it");
        }
        return decision.get();
    }

    /** One audit row per step; the reason names both users once a second user acted. */
    private void record(BankLimitChange change, String action, String actor, String reason, Instant now) {
        String who = change.decidedBy() == null
            ? "proposed by " + change.proposedBy()
            : "proposed by " + change.proposedBy() + ", decided by " + change.decidedBy();
        String text = change.limitType() + "/" + change.channel() + " daily " + change.dailyLimit().minorUnits()
            + " per payment " + change.perPaymentLimit().minorUnits() + " " + change.dailyLimit().currency().getCurrencyCode()
            + " minor; " + who + (reason == null ? "" : "; " + reason);
        audit.insertAudit(new ControlAuditEntry(change.tenantId(), "aud_" + ids.get(), ControlKind.BANK_LIMIT_CAP,
            change.changeId(), null, action, actor, text, now));
    }

    private static Map<String, Object> payload(BankLimitChange c, String actor) {
        Map<String, Object> data = new LinkedHashMap<>();
        data.put("controlKind", ControlKind.BANK_LIMIT_CAP.name());
        data.put("changeId", c.changeId());
        data.put("limitType", c.limitType());
        data.put("channel", c.channel());
        data.put("dailyLimit", Map.of("currency", c.dailyLimit().currency().getCurrencyCode(), "amountMinor", c.dailyLimit().minorUnits()));
        data.put("perPaymentLimit", Map.of("currency", c.perPaymentLimit().currency().getCurrencyCode(),
            "amountMinor", c.perPaymentLimit().minorUnits()));
        data.put("status", c.status().name());
        data.put("proposedBy", c.proposedBy());
        if (c.decidedBy() != null) {
            data.put("decidedBy", c.decidedBy());
        }
        data.put("reason", c.decisionReason() != null ? c.decisionReason() : c.reason());
        data.put("actor", actor);
        data.put("version", c.version());
        return data;
    }
}
