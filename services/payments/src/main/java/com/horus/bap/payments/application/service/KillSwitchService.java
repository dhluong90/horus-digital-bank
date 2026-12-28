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
import java.util.Comparator;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.function.Supplier;
import java.util.stream.Stream;

/**
 * Maker-checker over the kill switch of a payment type (#305): one operator proposes, a different operator approves or rejects.
 * Each step writes an audit row and an outbox event in the transaction of the change. Approval takes effect for the next
 * order; an order that already passed creation is not touched.
 *
 * <p>A type can be stopped for more than one reason. Each stop stays in force until the type resumes, and a request to resume names the
 * stops it lifts, so none is lifted that its two operators did not see (#650).
 */
public class KillSwitchService implements KillSwitchUseCase {

    private final KillSwitchStore store;
    private final ControlStore audit;
    private final EventPublisher events;
    private final Clock clock;
    private final Supplier<String> ids;
    private final SwitchTypes types;

    public KillSwitchService(KillSwitchStore store, ControlStore audit, EventPublisher events, Clock clock, Supplier<String> ids,
                             SwitchTypes types) {
        this.store = store;
        this.audit = audit;
        this.events = events;
        this.clock = clock;
        this.ids = ids;
        this.types = types;
    }

    @Override
    public KillSwitchChange propose(Propose c) {
        types.requireSent(c.paymentType());
        Instant now = clock.instant();
        String type = types.canonical(c.paymentType());
        List<String> lifts = c.switchOff() ? List.of() : changeIds(stopsOf(c.tenantId(), type));
        KillSwitchChange change = KillSwitchChange.propose(c.tenantId(), "ksc_" + ids.get(), type, c.switchOff(), c.reason(), c.actor(), now,
            lifts);
        store.insertChange(change);
        record(change, "TYPE_SWITCH_PROPOSED", c.actor(), change.reason(), now, List.of());
        events.controlChanged("payments.control.type-switch-proposed.v1", c.tenantId(), change.changeId(), c.correlationId(),
            payload(change, c.actor(), List.of()));
        return change;
    }

    @Override
    public KillSwitchChange approve(Approve c) {
        Instant now = clock.instant();
        KillSwitchChange change = lockPending(c.tenantId(), c.changeId(), c.expectedVersion());
        types.requireSent(change.paymentType());
        KillSwitchChange approved = decide(change, c.actor(), () -> change.approve(c.actor(), now));
        store.lockType(c.tenantId(), change.paymentType());
        List<TypeKillSwitch> stops = stopsOf(c.tenantId(), change.paymentType());
        if (!change.switchOff() && !new HashSet<>(changeIds(stops)).equals(new HashSet<>(change.lifts()))) {
            throw ProblemException.conflict("KILL_SWITCH_CHANGED", "The stops in force for " + change.paymentType()
                + " are not the ones this request was made to lift. Reject it and propose a new one.");
        }
        if (!store.updateChange(approved, change.version())) {
            throw new ControlVersionConflict("Kill switch change version changed concurrently");
        }
        List<TypeKillSwitch> replaced = clear(approved, stops);
        store.upsertSwitch(new TypeKillSwitch(approved.tenantId(), approved.paymentType(), approved.switchOff(), approved.reason(),
            approved.changeId(), approved.proposedBy(), c.actor(), now));
        record(approved, "TYPE_SWITCH_APPROVED", c.actor(), approved.reason(), now, replaced);
        events.controlChanged("payments.control.type-switch-approved.v1", c.tenantId(), approved.changeId(), c.correlationId(),
            payload(approved, c.actor(), replaced));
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
        record(rejected, "TYPE_SWITCH_REJECTED", c.actor(), rejected.decisionReason(), now, List.of());
        events.controlChanged("payments.control.type-switch-rejected.v1", c.tenantId(), rejected.changeId(), c.correlationId(),
            payload(rejected, c.actor(), List.of()));
        return rejected;
    }

    @Override
    public KillSwitchChange get(String tenantId, String changeId) {
        return store.findChange(tenantId, changeId).map(this::named).orElseThrow(() -> new KillSwitchChangeNotFound(changeId));
    }

    @Override
    public List<KillSwitchChange> list(String tenantId, KillSwitchChangeStatus status) {
        return store.listChanges(tenantId, status).stream().map(this::named).toList();
    }

    @Override
    public List<TypeState> switches(String tenantId) {
        return types.inForce(store.listSwitches(tenantId)).stream().filter(s -> types.canSwitch(s.paymentType()))
            .map(s -> new TypeState(s, s.switchOff() ? stopsOf(tenantId, s.paymentType()) : List.of())).toList();
    }

    @Override
    public List<String> switchableTypes() {
        return List.copyOf(types.offered());
    }

    /**
     * Every stop in force for the payment type, stored under any of its names, newest first. None while the type runs: an earlier stop still
     * stored then was lifted by the previous release after a rollback, which does not know that table.
     */
    private List<TypeKillSwitch> stopsOf(String tenantId, String paymentType) {
        List<TypeKillSwitch> current = store.listSwitches(tenantId);
        if (!types.stops(current, paymentType)) {
            return List.of();
        }
        return Stream.concat(current.stream().filter(TypeKillSwitch::switchOff), store.listEarlierStops(tenantId).stream())
            .filter(s -> types.canonical(s.paymentType()).equals(paymentType))
            .sorted(Comparator.comparing(TypeKillSwitch::approvedAt).reversed().thenComparing(TypeKillSwitch::changeId)).toList();
    }

    private static List<String> changeIds(List<TypeKillSwitch> stops) {
        return stops.stream().map(TypeKillSwitch::changeId).toList();
    }

    /**
     * Makes room for the one row of the type, kept under the name its orders are sent under, so no switch under another name stays behind.
     * A new stop keeps the stops in force beside it. Resuming, or stopping a type that runs, leaves none behind.
     *
     * @return the switches that are gone, as they were stored
     */
    private List<TypeKillSwitch> clear(KillSwitchChange approved, List<TypeKillSwitch> stops) {
        String tenantId = approved.tenantId();
        var names = types.names(approved.paymentType());
        List<TypeKillSwitch> rows = store.listSwitches(tenantId).stream().filter(s -> names.contains(s.paymentType())).toList();
        List<TypeKillSwitch> on = rows.stream().filter(s -> !s.switchOff()).toList();
        store.deleteSwitches(tenantId, names);
        if (approved.switchOff() && !stops.isEmpty()) {
            rows.stream().filter(TypeKillSwitch::switchOff).forEach(store::insertEarlierStop);
            return on;
        }
        store.deleteEarlierStops(tenantId, names);
        return Stream.concat(stops.stream(), on.stream()).toList();
    }

    /** A change made before #650 may be stored under another name; everyone reads it under the name its switch is kept under. */
    private KillSwitchChange named(KillSwitchChange change) {
        return change.named(types.canonical(change.paymentType()));
    }

    private KillSwitchChange lockPending(String tenantId, String changeId, long expectedVersion) {
        KillSwitchChange change = store.findChangeForUpdate(tenantId, changeId).map(this::named)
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
    private void record(KillSwitchChange change, String action, String actor, String reason, Instant now,
                        List<TypeKillSwitch> replaced) {
        String who = change.decidedBy() == null
            ? "proposed by " + change.proposedBy()
            : "proposed by " + change.proposedBy() + ", decided by " + change.decidedBy();
        String text = change.paymentType() + " " + (change.switchOff() ? "switch off" : "switch on") + "; " + who
            + (reason == null ? "" : "; " + reason);
        audit.insertAudit(new ControlAuditEntry(change.tenantId(), "aud_" + ids.get(), ControlKind.PAYMENT_TYPE_SWITCH,
            change.changeId(), null, action, actor, text, now, replaced));
    }

    private static Map<String, Object> payload(KillSwitchChange c, String actor, List<TypeKillSwitch> replaced) {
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
        if (!c.lifts().isEmpty()) {
            data.put("liftsChangeIds", c.lifts());
        }
        if (!replaced.isEmpty()) {
            data.put("replacedSwitches", replaced.stream().map(KillSwitchService::replacedPayload).toList());
        }
        return data;
    }

    private static Map<String, Object> replacedPayload(TypeKillSwitch s) {
        Map<String, Object> data = new LinkedHashMap<>();
        data.put("changeId", s.changeId());
        data.put("paymentType", s.paymentType());
        data.put("killSwitch", s.switchOff());
        data.put("reason", s.reason());
        data.put("proposedBy", s.proposedBy());
        data.put("approvedBy", s.approvedBy());
        data.put("approvedAt", s.approvedAt().toString());
        return data;
    }
}
