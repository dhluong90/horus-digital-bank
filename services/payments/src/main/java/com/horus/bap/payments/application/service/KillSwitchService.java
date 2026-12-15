package com.horus.bap.payments.application.service;

import com.horus.bap.commons.web.ProblemException;
import com.horus.bap.payments.application.port.in.KillSwitchUseCase;
import com.horus.bap.payments.application.port.out.ControlStore;
import com.horus.bap.payments.application.port.out.EventPublisher;
import com.horus.bap.payments.application.port.out.KillSwitchStore;
import com.horus.bap.payments.domain.model.ControlAuditEntry;
import com.horus.bap.payments.domain.model.ControlKind;
import com.horus.bap.payments.domain.model.KillSwitchChange;
import com.horus.bap.payments.domain.model.KillSwitchChangeStatus;
import com.horus.bap.payments.domain.model.TypeKillSwitch;
import java.time.Clock;
import java.time.Instant;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.function.Predicate;
import java.util.function.Supplier;

/**
 * Maker-checker over the kill switch of a payment type (#305): one operator proposes, a different operator approves or rejects.
 * Each step writes an audit row and an outbox event in the transaction of the change. Approval takes effect for the next
 * order; an order that already passed creation is not touched.
 */
public class KillSwitchService implements KillSwitchUseCase {

    private final KillSwitchStore store;
    private final ControlStore audit;
    private final EventPublisher events;
    private final Clock clock;
    private final Supplier<String> ids;
    private final Predicate<String> knownType;

    public KillSwitchService(KillSwitchStore store, ControlStore audit, EventPublisher events, Clock clock, Supplier<String> ids,
                             Predicate<String> knownType) {
        this.store = store;
        this.audit = audit;
        this.events = events;
        this.clock = clock;
        this.ids = ids;
        this.knownType = knownType;
    }

    @Override
    public KillSwitchChange propose(Propose c) {
        if (c.paymentType() == null || !knownType.test(c.paymentType().trim())) {
            throw ProblemException.unprocessable("PAYMENT_TYPE_UNKNOWN", "Unknown payment type",
                "Payment type " + c.paymentType() + " is not in the bank profile.");
        }
        Instant now = clock.instant();
        KillSwitchChange change = KillSwitchChange.propose(c.tenantId(), "ksc_" + ids.get(), c.paymentType(), c.switchOff(),
            c.reason(), c.actor(), now);
        store.insertChange(change);
        record(change, "TYPE_SWITCH_PROPOSED", c.actor(), change.reason(), now);
        events.controlChanged("payments.control.type-switch-proposed.v1", c.tenantId(), change.changeId(), c.correlationId(),
            payload(change, c.actor()));
        return change;
    }

    @Override
    public KillSwitchChange approve(Approve c) {
        Instant now = clock.instant();
        KillSwitchChange change = lockPending(c.tenantId(), c.changeId(), c.expectedVersion());
        KillSwitchChange approved = decide(change, c.actor(), () -> change.approve(c.actor(), now));
        if (!store.updateChange(approved, change.version())) {
            throw new ControlVersionConflict("Kill switch change version changed concurrently");
        }
        store.upsertSwitch(new TypeKillSwitch(approved.tenantId(), approved.paymentType(), approved.switchOff(), approved.reason(),
            approved.changeId(), approved.proposedBy(), c.actor(), now));
        record(approved, "TYPE_SWITCH_APPROVED", c.actor(), approved.reason(), now);
        events.controlChanged("payments.control.type-switch-approved.v1", c.tenantId(), approved.changeId(), c.correlationId(),
            payload(approved, c.actor()));
        return approved;
    }

    @Override
    public KillSwitchChange reject(Reject c) {
        Instant now = clock.instant();
        if (c.reason() == null || c.reason().isBlank()) {
            throw new IllegalArgumentException("reason is required");
        }
        KillSwitchChange change = lockPending(c.tenantId(), c.changeId(), c.expectedVersion());
        KillSwitchChange rejected = decide(change, c.actor(), () -> change.reject(c.actor(), c.reason(), now));
        if (!store.updateChange(rejected, change.version())) {
            throw new ControlVersionConflict("Kill switch change version changed concurrently");
        }
        record(rejected, "TYPE_SWITCH_REJECTED", c.actor(), rejected.decisionReason(), now);
        events.controlChanged("payments.control.type-switch-rejected.v1", c.tenantId(), rejected.changeId(), c.correlationId(),
            payload(rejected, c.actor()));
        return rejected;
    }

    @Override
    public KillSwitchChange get(String tenantId, String changeId) {
        return store.findChange(tenantId, changeId).orElseThrow(() -> new KillSwitchChangeNotFound(changeId));
    }

    @Override
    public List<KillSwitchChange> list(String tenantId, KillSwitchChangeStatus status) {
        return store.listChanges(tenantId, status);
    }

    @Override
    public List<TypeKillSwitch> switches(String tenantId) {
        return store.listSwitches(tenantId);
    }

    private KillSwitchChange lockPending(String tenantId, String changeId, long expectedVersion) {
        KillSwitchChange change = store.findChangeForUpdate(tenantId, changeId)
            .orElseThrow(() -> new KillSwitchChangeNotFound(changeId));
        if (change.version() != expectedVersion) {
            throw new ControlVersionConflict("Expected change version " + expectedVersion + " but found " + change.version());
        }
        if (!change.isPending()) {
            throw new KillSwitchChangeStateConflict("Kill switch change " + changeId + " is already " + change.status());
        }
        return change;
    }

    private static KillSwitchChange decide(KillSwitchChange change, String actor, Supplier<KillSwitchChange> decision) {
        if (change.proposedBy().equals(actor)) {
            throw new FourEyesViolation("The operator who proposed a kill switch change cannot decide it");
        }
        return decision.get();
    }

    /** One audit row per step; the reason names both users once a second user acted. */
    private void record(KillSwitchChange change, String action, String actor, String reason, Instant now) {
        String who = change.decidedBy() == null
            ? "proposed by " + change.proposedBy()
            : "proposed by " + change.proposedBy() + ", decided by " + change.decidedBy();
        String text = change.paymentType() + " " + (change.switchOff() ? "switch off" : "switch on") + "; " + who
            + (reason == null ? "" : "; " + reason);
        audit.insertAudit(new ControlAuditEntry(change.tenantId(), "aud_" + ids.get(), ControlKind.PAYMENT_TYPE_SWITCH,
            change.changeId(), null, action, actor, text, now));
    }

    private static Map<String, Object> payload(KillSwitchChange c, String actor) {
        Map<String, Object> data = new LinkedHashMap<>();
        data.put("controlKind", ControlKind.PAYMENT_TYPE_SWITCH.name());
        data.put("changeId", c.changeId());
        data.put("paymentType", c.paymentType());
        data.put("killSwitch", c.switchOff());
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
