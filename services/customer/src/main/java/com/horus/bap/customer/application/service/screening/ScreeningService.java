package com.horus.bap.customer.application.service.screening;

import com.horus.bap.customer.application.port.in.screening.ScreeningUseCase;
import com.horus.bap.customer.application.port.out.screening.Once;
import com.horus.bap.customer.application.port.out.screening.ScreeningStore;
import com.horus.bap.customer.application.port.out.screening.ScreeningStore.AuditEntry;
import com.horus.bap.customer.application.port.out.screening.ScreeningStore.Detail;
import com.horus.bap.customer.application.port.out.screening.Tx;
import com.horus.bap.customer.domain.screening.Action;
import com.horus.bap.customer.domain.screening.CaseStatus;
import com.horus.bap.customer.domain.screening.ControlChange;
import com.horus.bap.customer.domain.screening.Hit;
import com.horus.bap.customer.domain.screening.Hold;
import com.horus.bap.customer.domain.screening.HoldKind;
import com.horus.bap.customer.domain.screening.Projection;
import com.horus.bap.customer.domain.screening.ScreeningCase;
import java.time.Clock;
import java.time.Instant;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import java.util.function.Supplier;
import java.util.function.UnaryOperator;

/**
 * Cases, the hold ledger and maker-checker dispositions (ADR-0012 decisions 3 to 5, 9, 11, 12).
 *
 * <p>Every state change runs in one local transaction that writes the hold, the party projection, the case, the proposal and the audit
 * rows together. Lock order is proposal, case, party; a run that finds an existing case takes the same order.
 * The party flags are written only by {@link #recompute}.
 */
public class ScreeningService implements ScreeningUseCase {

    private static final String SYSTEM = "system:rescreen";
    private static final int MAX_REASON = 500;
    /** Refusals that are attempts to get round maker-checker or the proposal seal; each leaves an audit row in its own transaction. */
    private static final Set<String> AUDITED_REFUSALS = Set.of("MAKER_CANNOT_APPROVE", "MAKER_ROLE_REQUIRED", "CHECKER_ROLE_REQUIRED",
            "PROPOSAL_TAMPERED", "CASE_CHANGED");

    private final ScreeningStore store;
    private final Once once;
    private final Tx tx;
    private final Clock clock;
    private final ScreeningPolicy policy;
    private final Supplier<String> caseIds;
    private final Supplier<String> changeIds;
    private final Supplier<String> holdIds;
    private final Supplier<String> auditIds;
    private final UnaryOperator<String> seal;

    public ScreeningService(ScreeningStore store, Once once, Tx tx, Clock clock, ScreeningPolicy policy, Supplier<String> caseIds,
                            Supplier<String> changeIds, Supplier<String> holdIds, Supplier<String> auditIds, UnaryOperator<String> seal) {
        policy.validate();
        this.store = store;
        this.once = once;
        this.tx = tx;
        this.clock = clock;
        this.policy = policy;
        this.caseIds = caseIds;
        this.changeIds = changeIds;
        this.holdIds = holdIds;
        this.auditIds = auditIds;
        this.seal = seal;
    }

    // ---- a run reports a hit ----

    @Override
    public Opened openCase(String tenantId, Hit hit) {
        return tx.run(() -> {
            Optional<ScreeningCase> live = store.findLiveCase(tenantId, hit.partyId(), hit.listId(), hit.entryId());
            if (live.isPresent()) {
                // same order as an approval: case, then party
                ScreeningCase locked = store.lockCase(tenantId, live.get().caseId()).orElseThrow();
                if (!locked.closedForNewMatches()) {
                    String lifecycle = lockedParty(tenantId, hit.partyId());
                    return seenAgain(tenantId, locked, hit, lifecycle);
                }
            }
            String lifecycle = lockedParty(tenantId, hit.partyId());
            Instant now = clock.instant();
            ScreeningCase fresh = ScreeningCase.open(tenantId, caseIds.get(), hit, now);
            store.insertCase(fresh);
            audit(tenantId, SYSTEM, "SYSTEM", "CASE_OPENED", "CASE", fresh.caseId(), hit.runId(), hit.listVersions(), null, null,
                    caseView(fresh), of(fresh, hit.runId()));
            boolean placed = placeInterimIfDue(tenantId, fresh, lifecycle, now);
            return new Opened(fresh.caseId(), Outcome.OPENED, placed);
        });
    }

    private Opened seenAgain(String tenantId, ScreeningCase c, Hit hit, String lifecycle) {
        Instant now = clock.instant();
        boolean sameRunAndMatch = hit.runId().equals(c.lastSeenRunId()) && hit.entryVersion().equals(c.entryVersion())
                && hit.hitClass() == c.hitClass();
        if (sameRunAndMatch) { // a replayed page of the same run
            return new Opened(c.caseId(), Outcome.SEEN, false);
        }
        boolean reopen = c.status() == CaseStatus.DISMISSED
                && (!hit.entryVersion().equals(c.entryVersion()) || hit.hitClass().compareTo(c.hitClass()) > 0);
        ScreeningCase next = c.seenBy(hit, reopen ? CaseStatus.OPEN : c.status(), now);
        store.updateCase(next);
        if (reopen) {
            audit(tenantId, SYSTEM, "SYSTEM", "CASE_REOPENED", "CASE", c.caseId(), hit.runId(), hit.listVersions(), "RISK_ROSE",
                    Map.of("score", c.score(), "class", c.hitClass().name(), "entryVersion", c.entryVersion()), caseView(next),
                    of(c, hit.runId()));
        } else {
            audit(tenantId, SYSTEM, "SYSTEM", "CASE_SEEN_AGAIN", "CASE", c.caseId(), hit.runId(), hit.listVersions(), null,
                    Map.of("lastSeenRunId", c.lastSeenRunId(), "score", c.score()), caseView(next), of(c, hit.runId()));
        }
        boolean placed = placeInterimIfDue(tenantId, next, lifecycle, now);
        return new Opened(c.caseId(), reopen ? Outcome.REOPENED : Outcome.SEEN, placed);
    }

    /** The interim hold: only for a class at or above the profile value, only when the case owns no active hold, never on a closed case. */
    private boolean placeInterimIfDue(String tenantId, ScreeningCase c, String lifecycle, Instant now) {
        if (!policy.placesInterimHold(c.hitClass()) || c.status() == CaseStatus.DISMISSED || c.status() == CaseStatus.CLOSED) {
            return false;
        }
        List<Hold> active = store.activeHolds(tenantId, c.partyId());
        if (active.stream().anyMatch(h -> h.ownedByCase(c.caseId()))) {
            return false;
        }
        Hold interim = new Hold(holdIds.get(), c.partyId(), HoldKind.INTERIM, Hold.CASE, c.caseId());
        store.insertHold(tenantId, interim, "SYSTEM", SYSTEM, now);
        audit(tenantId, SYSTEM, "SYSTEM", "INTERIM_HOLD_PLACED", "CASE", c.caseId(), c.runId(), c.listVersions(), c.hitClass().name(),
                null, Map.of("holdId", interim.holdId(), "kind", "INTERIM"), of(c, c.runId()));
        recompute(tenantId, c.partyId(), lifecycle);
        return true;
    }

    // ---- maker ----

    @Override
    public Proposal propose(String tenantId, Actor maker, String caseId, Action action, String reason, String key) {
        requireActor(maker);
        String why = cleanReason(reason);
        if (!policy.enabled(action)) {
            throw new ScreeningRefused(422, "ACTION_NOT_ENABLED", action + " is not enabled for this bank.");
        }
        try {
            requireRole(maker, policy.makerRole(action), "MAKER_ROLE_REQUIRED");
        } catch (ScreeningRefused r) {
            recordRefusal(tenantId, maker, "CASE", caseId, null, r, key);
            throw r;
        }
        String request = caseId + '\n' + action + '\n' + why + '\n' + maker.id();
        return once.run(tenantId, "screening.propose", key, request, Proposal.class, () -> tx.run(() -> {
            ScreeningCase c = store.lockCase(tenantId, caseId).orElseThrow(() -> notFound("CASE_NOT_FOUND", "No such case."));
            if (store.hasPendingChange(tenantId, caseId)) {
                throw new ScreeningRefused(409, "PROPOSAL_ALREADY_PENDING", "The case already has a pending proposal.");
            }
            if (c.status() != action.requiredCaseStatus()) {
                throw new ScreeningRefused(409, "CASE_NOT_OPEN", action + " cannot be proposed on a case that is " + c.status() + ".");
            }
            if (action == Action.LIFT && store.activeHolds(tenantId, c.partyId()).stream().noneMatch(h -> h.ownedByCase(caseId))) {
                throw new ScreeningRefused(409, "CASE_NOT_OPEN", "The case owns no active hold to lift.");
            }
            Instant now = clock.instant();
            ScreeningCase moved = c.withStatus(action.proposedStatus(), now);
            store.updateCase(moved);
            ControlChange change = ControlChange.propose(tenantId, changeIds.get(), caseId, moved.version(), c.partyId(), action, why,
                    maker.id(), now, seal);
            store.insertChange(change);
            audit(tenantId, maker.id(), "OPERATOR", "PROPOSED", "CHANGE", change.changeId(), c.runId(), c.listVersions(), action.name(),
                    Map.of("caseStatus", c.status().name(), "caseVersion", c.version()),
                    Map.of("caseStatus", moved.status().name(), "caseVersion", moved.version(), "caseId", caseId),
                    new Detail(c.partyId(), caseId, change.contentHash(), why, null, key));
            return view(change, null);
        }));
    }

    // ---- checker ----

    @Override
    public Proposal approve(String tenantId, Actor checker, String changeId, String key) {
        requireActor(checker);
        String request = changeId + '\n' + checker.id();
        return once.run(tenantId, "screening.approve", key, request, Proposal.class, () -> refusalsAudited(tenantId, checker, changeId, key, () -> tx.run(() -> {
            ControlChange change = store.lockChange(tenantId, changeId).orElseThrow(() -> notFound("PROPOSAL_NOT_FOUND", "No such proposal."));
            if (change.status() != ControlChange.Status.PENDING) {
                throw new ScreeningRefused(409, "PROPOSAL_NOT_PENDING", "The proposal is already decided.");
            }
            ScreeningCase c = store.lockCase(tenantId, change.caseId()).orElseThrow();
            String lifecycle = lockedParty(tenantId, change.partyId());
            refuseSelf(checker, change);
            requireRole(checker, policy.checkerRole(change.action()), "CHECKER_ROLE_REQUIRED");
            if (!change.intact(seal)) {
                throw new ScreeningRefused(409, "PROPOSAL_TAMPERED", "The proposal does not match its hash.");
            }
            if (c.version() != change.caseVersion()) {
                throw new ScreeningRefused(409, "CASE_CHANGED", "The case changed after the proposal. Reject it and propose again.");
            }
            Instant now = clock.instant();
            Action action = change.action();
            List<Hold> own = store.activeHolds(tenantId, c.partyId()).stream().filter(h -> h.ownedByCase(c.caseId())).toList();
            switch (action) {
                case RESTRICT, SUSPEND -> {
                    Hold fin = new Hold(holdIds.get(), c.partyId(), action.finalHold(), Hold.CASE, c.caseId());
                    own.stream().filter(h -> h.kind() == HoldKind.INTERIM)
                            .forEach(h -> release(tenantId, c, h, checker.id(), "HOLD_CONVERTED", now, fin.holdId(), key));
                    store.insertHold(tenantId, fin, "OPERATOR", checker.id(), now);
                    audit(tenantId, checker.id(), "OPERATOR", "HOLD_PLACED", "CASE", c.caseId(), c.runId(), c.listVersions(), action.name(),
                            null, Map.of("holdId", fin.holdId(), "kind", fin.kind().name()),
                            new Detail(c.partyId(), c.caseId(), change.contentHash(), change.reason(), null, key));
                }
                case DISMISS, LIFT -> own.forEach(h -> release(tenantId, c, h, checker.id(), "HOLD_RELEASED", now, null, key));
            }
            Projection p = recompute(tenantId, c.partyId(), lifecycle);
            ScreeningCase next = c.withStatus(action.approvedStatus(), now);
            store.updateCase(next);
            ControlChange decided = change.decided(ControlChange.Status.APPROVED, checker.id(), null, now);
            store.updateChange(decided);
            int still = store.activeHolds(tenantId, c.partyId()).size();
            audit(tenantId, checker.id(), "OPERATOR", "APPROVED", "CHANGE", changeId, c.runId(), c.listVersions(), action.name(),
                    Map.of("caseStatus", c.status().name()),
                    Map.of("caseStatus", next.status().name(), "restricted", p.restricted(), "status", p.status(), "stillHeldBy", still),
                    new Detail(c.partyId(), c.caseId(), change.contentHash(), change.reason(), null, key));
            return view(decided, action.releasesControl() ? still : null);
        })));
    }

    @Override
    public Proposal reject(String tenantId, Actor checker, String changeId, String reason, String key) {
        requireActor(checker);
        String why = cleanReason(reason);
        String request = changeId + '\n' + why + '\n' + checker.id();
        return once.run(tenantId, "screening.reject", key, request, Proposal.class, () -> refusalsAudited(tenantId, checker, changeId, key, () -> tx.run(() -> {
            ControlChange change = store.lockChange(tenantId, changeId).orElseThrow(() -> notFound("PROPOSAL_NOT_FOUND", "No such proposal."));
            if (change.status() != ControlChange.Status.PENDING) {
                throw new ScreeningRefused(409, "PROPOSAL_NOT_PENDING", "The proposal is already decided.");
            }
            ScreeningCase c = store.lockCase(tenantId, change.caseId()).orElseThrow();
            refuseSelf(checker, change);
            requireRole(checker, policy.checkerRole(change.action()), "CHECKER_ROLE_REQUIRED");
            Instant now = clock.instant();
            ScreeningCase back = c.withStatus(change.action().rejectedStatus(), now);
            store.updateCase(back);
            ControlChange decided = change.decided(ControlChange.Status.REJECTED, checker.id(), why, now);
            store.updateChange(decided);
            audit(tenantId, checker.id(), "OPERATOR", "REJECTED", "CHANGE", changeId, c.runId(), c.listVersions(), change.action().name(),
                    Map.of("caseStatus", c.status().name()), Map.of("caseStatus", back.status().name()),
                    new Detail(c.partyId(), c.caseId(), change.contentHash(), change.reason(), why, key));
            return view(decided, null);
        })));
    }

    // ---- reads ----

    @Override
    public ScreeningCase getCase(String tenantId, String caseId) {
        return store.readCase(tenantId, caseId).orElseThrow(() -> notFound("CASE_NOT_FOUND", "No such case."));
    }

    @Override
    public List<ScreeningCase> casesByStatus(String tenantId, String status) {
        return store.casesByStatus(tenantId, status);
    }

    // ---- helpers ----

    private void release(String tenantId, ScreeningCase c, Hold h, String by, String event, Instant now, String convertedTo, String key) {
        store.releaseHold(tenantId, h.holdId(), by, now);
        audit(tenantId, by, "OPERATOR", event, "CASE", c.caseId(), c.runId(), c.listVersions(), h.kind().name(),
                Map.of("holdId", h.holdId(), "kind", h.kind().name()), convertedTo == null ? null : Map.of("convertedToHoldId", convertedTo),
                of(c, key));
    }

    /** Runs a decision; a refusal that tries to get round maker-checker or the seal is audited in its own transaction before it is rethrown. */
    private <T> T refusalsAudited(String tenantId, Actor actor, String changeId, String key, Supplier<T> work) {
        try {
            return work.get();
        } catch (ScreeningRefused r) {
            recordRefusal(tenantId, actor, "CHANGE", changeId, changeId, r, key);
            throw r;
        }
    }

    private void recordRefusal(String tenantId, Actor actor, String subjectType, String subjectId, String changeId, ScreeningRefused r, String key) {
        if (!AUDITED_REFUSALS.contains(r.code())) {
            return;
        }
        tx.runSeparate(() -> {
            Detail d = new Detail(null, "CASE".equals(subjectType) ? subjectId : null, null, null, r.code(), key);
            if (changeId != null) {
                d = store.readChange(tenantId, changeId).map(ch -> new Detail(ch.partyId(), ch.caseId(), ch.contentHash(), ch.reason(), r.code(), key)).orElse(d);
            } else {
                d = store.readCase(tenantId, subjectId).map(cs -> new Detail(cs.partyId(), cs.caseId(), null, null, r.code(), key)).orElse(d);
            }
            store.appendAudit(new AuditEntry(tenantId, auditIds.get(), actor == null || actor.id() == null ? "unknown" : actor.id(), "OPERATOR",
                    "REFUSED", subjectType, subjectId, null, null, r.code(), clock.instant(), null, null, d));
            return Boolean.TRUE;
        });
    }

    private static Detail of(ScreeningCase c, String correlationId) {
        return new Detail(c.partyId(), c.caseId(), null, null, null, correlationId);
    }

    /** Recomputes cus_party.restricted and status from the active holds. Call with the party row locked. */
    private Projection recompute(String tenantId, String partyId, String lifecycle) {
        Projection p = Projection.of(lifecycle, store.activeHolds(tenantId, partyId));
        store.writeProjection(tenantId, partyId, p);
        return p;
    }

    private String lockedParty(String tenantId, String partyId) {
        return store.lockParty(tenantId, partyId).orElseThrow(() -> notFound("PARTY_NOT_FOUND", "No such party."));
    }

    private void refuseSelf(Actor checker, ControlChange change) {
        if (checker.id().equals(change.makerId())) {
            throw new ScreeningRefused(403, "MAKER_CANNOT_APPROVE", "The person who proposed a change cannot decide it.");
        }
    }

    private static void requireActor(Actor a) {
        if (a == null || a.id() == null || a.id().isBlank()) {
            throw new ScreeningRefused(403, "OPERATOR_REQUIRED", "A named operator is required.");
        }
    }

    private static void requireRole(Actor a, String role, String code) {
        if (role == null || role.isBlank() || !a.roles().contains(role)) {
            throw new ScreeningRefused(403, code, "The role needed for this step is missing.");
        }
    }

    private static String cleanReason(String reason) {
        String r = reason == null ? "" : reason.strip();
        if (r.isEmpty() || r.length() > MAX_REASON || r.chars().anyMatch(Character::isISOControl)) {
            throw new ScreeningRefused(422, "VALIDATION_FAILED", "reason is required, at most " + MAX_REASON + " characters, no control characters.");
        }
        return r;
    }

    private static ScreeningRefused notFound(String code, String message) {
        return new ScreeningRefused(404, code, message);
    }

    private static Proposal view(ControlChange c, Integer stillHeldBy) {
        return new Proposal(c.changeId(), c.caseId(), c.caseVersion(), c.action(), c.reason(), c.status(), c.makerId(), c.checkerId(),
                c.proposedAt(), c.decidedAt(), stillHeldBy);
    }

    private static Map<String, Object> caseView(ScreeningCase c) {
        Map<String, Object> m = new LinkedHashMap<>();
        m.put("status", c.status().name());
        m.put("class", c.hitClass().name());
        m.put("score", c.score());
        m.put("entryVersion", c.entryVersion());
        m.put("version", c.version());
        return m;
    }

    private void audit(String tenantId, String actor, String actorType, String event, String subjectType, String subjectId, String runId,
                       Map<String, String> listVersions, String reasonCode, Map<String, Object> before, Map<String, Object> after,
                       Detail detail) {
        store.appendAudit(new AuditEntry(tenantId, auditIds.get(), actor, actorType, event, subjectType, subjectId, runId, listVersions,
                reasonCode, clock.instant(), before, after, detail));
    }
}
