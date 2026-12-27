package com.horus.bap.payments.application.service;

import com.horus.bap.commons.web.ProblemException;
import com.horus.bap.commons.web.Ulid;
import com.horus.bap.payments.application.port.in.OrderRepairHooks;
import com.horus.bap.payments.application.port.in.OrderV2UseCase;
import com.horus.bap.payments.application.port.in.Paged;
import com.horus.bap.payments.application.port.in.RepairUseCase;
import com.horus.bap.payments.application.port.out.HubStatusReads;
import com.horus.bap.payments.application.port.out.MoneyCaseStore;
import com.horus.bap.payments.application.port.out.OpsEvents;
import com.horus.bap.payments.application.port.out.PaymentHub;
import com.horus.bap.payments.application.port.out.RepairStore;
import com.horus.bap.payments.application.port.out.TraceStore;
import com.horus.bap.payments.application.port.out.Transactions;
import com.horus.bap.payments.config.OpsProperties;
import com.horus.bap.payments.domain.model.ops.HubCheck;
import com.horus.bap.payments.domain.model.ops.MoneyCase;
import com.horus.bap.payments.domain.model.ops.OpsActor;
import com.horus.bap.payments.domain.model.ops.RepairCase;
import com.horus.bap.payments.domain.model.ops.RepairCase.Action;
import com.horus.bap.payments.domain.model.ops.RepairRefused;
import java.time.Instant;
import java.util.List;
import java.util.Optional;

/**
 * The four-eyes repair queue (#328). One local transaction per state change writes the case, its audit row and its event. The hub is
 * asked only by status query, outside any transaction, and its answer is stored: an operator never types "settled" (D-126). This class
 * holds {@link HubStatusReads}, which has no submit, so no action can send an order to the hub again (D-082).
 */
public class RepairService implements RepairUseCase, OrderRepairHooks {

    static final String SYSTEM = "system";
    private static final String MAKER = "MAKER";
    private static final String CHECKER = "CHECKER";

    private final RepairStore store;
    private final MoneyCaseStore moneyCases;
    private final OpsEvents events;
    private final HubStatusReads hub;
    private final OrderV2UseCase orders;
    private final TraceStore orderRows;
    private final Transactions tx;
    private final OpsProperties.Repair props;
    private final OpsProperties.MoneyCase moneyProps;
    private final AlertService alerts;

    public RepairService(RepairStore store, MoneyCaseStore moneyCases, OpsEvents events, HubStatusReads hub, OrderV2UseCase orders,
                         TraceStore orderRows, Transactions tx, OpsProperties props, AlertService alerts) {
        this.alerts = alerts;
        this.store = store;
        this.moneyCases = moneyCases;
        this.events = events;
        this.hub = hub;
        this.orders = orders;
        this.orderRows = orderRows;
        this.tx = tx;
        this.props = props.repair();
        this.moneyProps = props.moneyCase();
    }

    // ---- intake ------------------------------------------------------------------------------------------------------

    @Override
    public RepairCase open(Open c) {
        if (!props.kinds().contains(c.kind())) {
            throw ProblemException.validation("kind", "kind must be one of " + props.kinds());
        }
        return tx.inTransaction(() -> {
            Optional<RepairCase> existing = store.findNotDoneForPaymentForUpdate(c.tenantId(), c.paymentId());
            if (existing.isPresent()) {
                return existing.get();
            }
            TraceStore.OrderRow order = orderRows.order(c.tenantId(), c.paymentId())
                    .orElseThrow(() -> ProblemException.notFound("PAYMENT_NOT_FOUND", "Payment order " + c.paymentId() + " not found."));
            Instant now = store.now();
            RepairCase made = RepairCase.open(c.tenantId(), Ulid.prefixed("rpr"), c.paymentId(), c.kind(), c.reasonCode(), c.reasonText(),
                    order.currency(), order.amountMinor(), now);
            if (!store.insert(made)) {
                return store.findNotDoneForPayment(c.tenantId(), c.paymentId()).orElseThrow();
            }
            store.audit(c.tenantId(), made.caseId(), made.paymentId(), "OPENED", SYSTEM, SYSTEM, "SYSTEM", null, null,
                    c.kind() + (c.reasonCode() == null ? "" : ": " + c.reasonCode()), now);
            events.repairOpened(made, c.correlationId());
            return made;
        });
    }

    @Override
    public void orderUnknown(String tenantId, String paymentId, String reasonCode, String correlationId) {
        open(new Open(tenantId, paymentId, props.unknownKind(), reasonCode == null ? "OUTCOME_UNKNOWN" : reasonCode, null, correlationId));
    }

    @Override
    public void orderLeftUnknown(String tenantId, String paymentId, String correlationId) {
        tx.inTransaction(() -> {
            store.findNotDoneForPaymentForUpdate(tenantId, paymentId).ifPresent(c -> {
                Instant now = store.now();
                RepairCase done = c.superseded(now);
                store.update(done);
                store.audit(tenantId, c.caseId(), c.paymentId(), "SUPERSEDED", SYSTEM, SYSTEM, "SYSTEM", null, null,
                        "The order is no longer UNKNOWN.", now);
                events.repairApproved(done, correlationId);
            });
            return null;
        });
    }

    // ---- reads -------------------------------------------------------------------------------------------------------

    @Override
    public Paged<RepairCase> list(String tenantId, RepairCase.Status status, String kind, String cursor, int limit) {
        OpsSupport.Position after = OpsSupport.decode(cursor);
        List<RepairCase> rows = store.list(tenantId, status, kind, after == null ? null : after.at(), after == null ? null : after.id(),
                limit + 1);
        if (rows.size() <= limit) {
            return new Paged<>(rows, null);
        }
        List<RepairCase> page = rows.subList(0, limit);
        RepairCase last = page.get(limit - 1);
        return new Paged<>(page, OpsSupport.encode(last.openedAt(), last.caseId()));
    }

    @Override
    public Detail detail(String tenantId, String caseId) {
        RepairCase c = load(tenantId, caseId);
        return new Detail(c, store.checks(tenantId, caseId), store.audit(tenantId, caseId),
                moneyCases.findBySource(tenantId, MoneyCase.Source.REPAIR, caseId).orElse(null));
    }

    // ---- the maker ---------------------------------------------------------------------------------------------------

    @Override
    public RepairCase claim(String tenantId, String caseId, OpsActor actor, String correlationId) {
        return tx.inTransaction(() -> {
            RepairCase c = lock(tenantId, caseId);
            Instant now = store.now();
            RepairCase next = store.update(guard(() -> c.claim(actor, now, props.leaseFor(tenantId))));
            store.audit(tenantId, caseId, c.paymentId(), "CLAIMED", actor.id(), actor.name(), MAKER, null, null,
                    "lease until " + next.leaseUntil(), now);
            return next;
        });
    }

    @Override
    public RepairCase releaseLease(String tenantId, String caseId, OpsActor actor, String correlationId) {
        return tx.inTransaction(() -> {
            RepairCase c = lock(tenantId, caseId);
            Instant now = store.now();
            boolean cleared = c.isCheckerClearing(actor);
            RepairCase next = store.update(guard(() -> c.releaseLease(actor, now)));
            store.audit(tenantId, caseId, c.paymentId(), cleared ? "LEASE_CLEARED_BY_CHECKER" : "LEASE_RELEASED", actor.id(), actor.name(),
                    cleared ? CHECKER : MAKER, cleared ? c.claimedBy() : null, cleared ? c.claimedByName() : null,
                    cleared ? "The lease of " + c.claimedByName() + " had run out." : null, now);
            return next;
        });
    }

    @Override
    public HubCheck checkHub(String tenantId, String caseId, OpsActor actor, String correlationId) {
        // The holder is checked first and the hub asked outside any transaction; the answer is stored in a new one.
        RepairCase before = load(tenantId, caseId);
        guard(() -> before.requireHolderAndRenew(actor, store.now(), props.leaseFor(tenantId)));
        String endToEndId = orderRows.order(tenantId, before.paymentId()).map(TraceStore.OrderRow::endToEndId)
                .orElseThrow(() -> ProblemException.notFound("PAYMENT_NOT_FOUND", "Payment order " + before.paymentId() + " not found."));
        PaymentHub.StatusAnswer answer = ask(tenantId, endToEndId);
        return tx.inTransaction(() -> {
            RepairCase c = lock(tenantId, caseId);
            Instant now = store.now();
            RepairCase renewed = guard(() -> c.requireHolderAndRenew(actor, now, props.leaseFor(tenantId)));
            HubCheck check = checkOf(c, answer, now, actor.id(), HubCheck.Source.OPERATOR_CHECK);
            store.update(renewed);
            store.insertCheck(check);
            store.audit(tenantId, caseId, c.paymentId(), "HUB_CHECKED", actor.id(), actor.name(), MAKER, null, null,
                    "hub says " + check.hubStatus() + (check.hubReference() == null ? "" : " " + check.hubReference()), now);
            return check;
        });
    }

    @Override
    public RepairCase prepare(String tenantId, String caseId, OpsActor actor, Prepare p, String correlationId) {
        if (p == null || p.action() == null) {
            throw ProblemException.validation("action", "action is required");
        }
        checkText("note", p.note());
        checkText("reasonCode", p.reasonCode());
        if (!takesReason(p.action()) && !isBlank(p.reasonCode())) {
            throw ProblemException.validation("reasonCode", "reasonCode is taken only with RESOLVE_FAILED or RELEASE");
        }
        return tx.inTransaction(() -> {
            RepairCase c = lock(tenantId, caseId);
            Instant now = store.now();
            RepairCase held = guard(() -> c.requireHolderAndRenew(actor, now, props.leaseFor(tenantId)));
            String checkId = requireEvidence(c, p);
            RepairCase next = store.update(guard(() -> held.prepared(actor, p.action(), blankToNull(p.reasonCode()), blankToNull(p.note()), checkId, now)));
            store.audit(tenantId, caseId, c.paymentId(), "PREPARED", actor.id(), actor.name(), MAKER, null, null,
                    p.action() + (isBlank(p.reasonCode()) ? "" : " " + p.reasonCode().strip()), now);
            events.repairPrepared(next, correlationId);
            return next;
        });
    }

    /** What the action rests on (D-126). Settled needs the hub's stored "settled"; failed needs its stored refusal; a release needs its stored "no such order". */
    private String requireEvidence(RepairCase c, Prepare p) {
        TraceStore.OrderRow order = orderRows.order(c.tenantId(), c.paymentId())
                .orElseThrow(() -> ProblemException.notFound("PAYMENT_NOT_FOUND", "Payment order " + c.paymentId() + " not found."));
        switch (p.action()) {
            case RAISE_MONEY_CASE -> {
                if (isBlank(p.note())) {
                    throw ProblemException.validation("note", "a note is required to raise a money case");
                }
                return store.latestCheck(c.tenantId(), c.caseId()).map(HubCheck::checkId).orElse(null);
            }
            case RESOLVE_SETTLED, RESOLVE_FAILED -> {
                requireOrderStatus(order, "UNKNOWN");
                HubCheck check = latestMatching(c, p);
                boolean ok = p.action() == Action.RESOLVE_SETTLED ? check.saysSettled() : check.saysRejected();
                if (!ok) {
                    throw ProblemException.unprocessable("HUB_EVIDENCE_REQUIRED", "Hub evidence required",
                            "The hub's stored answer is " + check.hubStatus() + "; it does not support "
                                    + (p.action() == Action.RESOLVE_SETTLED ? "resolving as settled." : "resolving as failed."));
                }
                if (p.action() == Action.RESOLVE_FAILED) {
                    requireFailedReason(p.reasonCode());
                }
                return check.checkId();
            }
            case RELEASE -> {
                if (!List.of("UNKNOWN", "AUTHORISED", "ROUTED", "SENT").contains(order.status())) {
                    throw ProblemException.conflict("PAYMENT_STATE_CONFLICT", "The order is " + order.status() + "; there is nothing to release.");
                }
                HubCheck check = latestMatching(c, p);
                if (!check.saysUnknownToHub()) {
                    throw ProblemException.unprocessable("HUB_EVIDENCE_REQUIRED", "Hub evidence required",
                            "The hub's stored answer is " + check.hubStatus() + "; an order is released only when the hub has no such order.");
                }
                requireFailedReason(p.reasonCode());
                return check.checkId();
            }
            default -> throw ProblemException.validation("action", "unknown action");
        }
    }

    private HubCheck latestMatching(RepairCase c, Prepare p) {
        HubCheck latest = store.latestCheck(c.tenantId(), c.caseId()).orElseThrow(() -> ProblemException.unprocessable(
                "HUB_EVIDENCE_REQUIRED", "Hub evidence required", "Check the hub first: the repair rests on the hub's stored answer."));
        if (p.hubCheckId() == null || !p.hubCheckId().equals(latest.checkId())) {
            throw ProblemException.unprocessable("HUB_EVIDENCE_REQUIRED", "Hub evidence required",
                    "Name the latest hub check of this case (" + latest.checkId() + ").");
        }
        return latest;
    }

    /** Only a failure or a release names a reason, and the reason is one of the bank's list: no free text reaches the checker. */
    private static boolean takesReason(Action action) {
        return action == Action.RESOLVE_FAILED || action == Action.RELEASE;
    }

    private void requireFailedReason(String code) {
        if (isBlank(code) || !props.failedReasons().contains(code)) {
            throw ProblemException.validation("reasonCode", "reasonCode must be one of " + props.failedReasons());
        }
    }

    private static void requireOrderStatus(TraceStore.OrderRow order, String expected) {
        if (!expected.equals(order.status())) {
            throw ProblemException.conflict("PAYMENT_STATE_CONFLICT",
                    "The order is " + order.status() + "; repair resolves only an " + expected + " order.");
        }
    }

    // ---- the checker -------------------------------------------------------------------------------------------------

    @Override
    public RepairCase approve(String tenantId, String caseId, OpsActor actor, String note, Long readVersion, String correlationId) {
        checkText("note", note);
        // Outside any transaction: validate who asks, and fetch the hub's answer again when the stored one is old (D-126).
        RepairCase seen = load(tenantId, caseId);
        guard(() -> seen.asRead(readVersion).approved(actor, RepairCase.Outcome.SETTLED, store.now()));
        if (seen.preparedAction() != Action.RAISE_MONEY_CASE) {
            refreshEvidenceIfOld(seen, actor);
        }
        return tx.inTransaction(() -> {
            RepairCase c = lock(tenantId, caseId);
            Instant now = store.now();
            guard(() -> c.asRead(readVersion));
            RepairCase approved = guard(() -> c.approved(actor, outcomeOf(c.preparedAction()), now));
            HubCheck evidence = c.preparedAction() == Action.RAISE_MONEY_CASE
                    ? store.latestCheck(tenantId, caseId).orElse(null) : requireStillTrue(c);
            RepairCase done = store.update(approved);
            store.audit(tenantId, caseId, c.paymentId(), "APPROVED", actor.id(), actor.name(), CHECKER, c.preparedBy(), c.preparedByName(),
                    c.preparedAction() + (isBlank(note) ? "" : ": " + note.strip()), now);
            apply(c, actor, evidence, correlationId);
            events.repairApproved(done, correlationId);
            return done;
        });
    }

    /** A stored answer older than the limit is asked for again; the new answer is stored, and the checker reads the same row the approval used. */
    private void refreshEvidenceIfOld(RepairCase c, OpsActor actor) {
        HubCheck prepared = c.preparedCheckId() == null ? null : store.findCheck(c.tenantId(), c.preparedCheckId()).orElse(null);
        Instant now = store.now();
        if (prepared != null && prepared.checkedAt().plus(props.evidenceMaxAge()).isAfter(now)) {
            return;
        }
        String endToEndId = orderRows.order(c.tenantId(), c.paymentId()).map(TraceStore.OrderRow::endToEndId)
                .orElseThrow(() -> ProblemException.notFound("PAYMENT_NOT_FOUND", "Payment order " + c.paymentId() + " not found."));
        PaymentHub.StatusAnswer answer = ask(c.tenantId(), endToEndId);
        tx.inTransaction(() -> {
            HubCheck fresh = checkOf(c, answer, store.now(), actor.id(), HubCheck.Source.APPROVAL_RECHECK);
            store.insertCheck(fresh);
            store.audit(c.tenantId(), c.caseId(), c.paymentId(), "HUB_RECHECKED", actor.id(), actor.name(), CHECKER, null, null,
                    "stored answer was old; hub says " + fresh.hubStatus(), store.now());
            return null;
        });
    }

    /** The latest stored answer must still support the prepared action: if the hub moved on, the checker cannot approve and rejects instead. */
    private HubCheck requireStillTrue(RepairCase c) {
        HubCheck latest = store.latestCheck(c.tenantId(), c.caseId())
                .orElseThrow(() -> ProblemException.unprocessable("HUB_EVIDENCE_REQUIRED", "Hub evidence required", "No stored hub answer."));
        boolean ok = switch (c.preparedAction()) {
            case RESOLVE_SETTLED -> latest.saysSettled();
            case RESOLVE_FAILED -> latest.saysRejected();
            case RELEASE -> latest.saysUnknownToHub();
            case RAISE_MONEY_CASE -> true;
        };
        if (!ok) {
            throw ProblemException.conflict("REPAIR_EVIDENCE_CHANGED",
                    "The hub now says " + latest.hubStatus() + ", so the prepared action no longer holds. Reject it with that reason.");
        }
        return latest;
    }

    private void apply(RepairCase c, OpsActor checker, HubCheck evidence, String correlationId) {
        switch (c.preparedAction()) {
            case RESOLVE_SETTLED, RESOLVE_FAILED -> tellCustomer(c, orders.resolve(c.tenantId(), c.paymentId(),
                    new OrderV2UseCase.Resolve(c.preparedAction() == Action.RESOLVE_SETTLED, "hub:" + evidence.hubReference() + "@" + evidence.checkId(),
                            c.caseId(), c.preparedBy(), checker.id(), c.preparedReasonCode()), correlationId),
                    c.preparedAction() == Action.RESOLVE_SETTLED ? AlertService.RepairOutcome.SETTLED : AlertService.RepairOutcome.FAILED, correlationId);
            case RELEASE -> tellCustomer(c, orders.releaseByRepair(c.tenantId(), c.paymentId(), c.preparedReasonCode(), correlationId),
                    AlertService.RepairOutcome.RELEASED, correlationId);
            case RAISE_MONEY_CASE -> raiseMoneyCase(c, evidence, correlationId);
        }
    }

    /** The customer is told what became of the payment, in the transaction of the approval, through the alert and its outbox event (#328). */
    private void tellCustomer(RepairCase c, OrderV2UseCase.View view, AlertService.RepairOutcome outcome, String correlationId) {
        var o = view.order();
        alerts.repairResolved(c.tenantId(), o.partyId(), c.caseId(), c.paymentId(), o.debtorAccountId(), o.amount(), o.creditorDisplayName(), outcome,
                store.now(), correlationId);
    }

    private void raiseMoneyCase(RepairCase c, HubCheck evidence, String correlationId) {
        Instant now = store.now();
        MoneyCaseStore.Stored stored = moneyCases.insertOnce(new MoneyCase(c.tenantId(), Ulid.prefixed("mny"), MoneyCase.Source.REPAIR, c.caseId(),
                c.paymentId(), evidence == null ? null : evidence.hubReference(), c.currency(), c.amountMinor(), moneyProps.owner(),
                moneyProps.financeInvolved(), now.plus(moneyProps.due()), false, c.preparedNote(), c.preparedBy(), c.preparedByName(), now));
        // Only the call that stored the case raises it: a replay sends no second event and writes no second audit row.
        if (stored.inserted()) {
            moneyCases.audit(c.tenantId(), "MONEY_CASE_RAISED", stored.moneyCase().moneyCaseId(), c.preparedBy(), c.preparedByName(), MAKER,
                    "from repair case " + c.caseId(), now);
            events.moneyCaseRaised(stored.moneyCase(), correlationId);
        }
    }

    @Override
    public RepairCase reject(String tenantId, String caseId, OpsActor actor, String reason, Long readVersion, String correlationId) {
        if (isBlank(reason)) {
            throw ProblemException.validation("reason", "a reason is required to reject");
        }
        checkText("reason", reason);
        return tx.inTransaction(() -> {
            RepairCase c = lock(tenantId, caseId);
            Instant now = store.now();
            RepairCase back = store.update(guard(() -> c.asRead(readVersion).rejected(actor, reason.strip(), now, props.flagAfterRejections())));
            store.audit(tenantId, caseId, c.paymentId(), "REJECTED", actor.id(), actor.name(), CHECKER, c.preparedBy(), c.preparedByName(),
                    reason.strip(), now);
            events.repairRejected(back, correlationId);
            return back;
        });
    }

    // ---- helpers -----------------------------------------------------------------------------------------------------

    private static RepairCase.Outcome outcomeOf(Action a) {
        return switch (a) {
            case RELEASE -> RepairCase.Outcome.RELEASED;
            case RESOLVE_SETTLED -> RepairCase.Outcome.SETTLED;
            case RESOLVE_FAILED -> RepairCase.Outcome.FAILED;
            case RAISE_MONEY_CASE -> RepairCase.Outcome.MONEY_CASE_RAISED;
        };
    }

    private PaymentHub.StatusAnswer ask(String tenantId, String endToEndId) {
        try {
            return hub.status(tenantId, endToEndId);
        } catch (PaymentHub.HubDown e) {
            throw ProblemException.unavailable("HUB_UNAVAILABLE", "The hub did not answer. Nothing was changed; try again.");
        }
    }

    private static HubCheck checkOf(RepairCase c, PaymentHub.StatusAnswer a, Instant now, String by, HubCheck.Source source) {
        var u = a.update();
        return new HubCheck(c.tenantId(), Ulid.prefixed("rhc"), c.caseId(), c.paymentId(), u.status(), u.hubReference(), u.statusAt(),
                a.submissionSeen(), a.finalStatus(), u.reasonCode(), u.isoReasonCode(), now, by, source);
    }

    private RepairCase load(String tenantId, String caseId) {
        return store.find(tenantId, caseId).orElseThrow(() -> notFound(caseId));
    }

    private RepairCase lock(String tenantId, String caseId) {
        return store.findForUpdate(tenantId, caseId).orElseThrow(() -> notFound(caseId));
    }

    private static ProblemException notFound(String caseId) {
        return ProblemException.notFound("REPAIR_CASE_NOT_FOUND", "Repair case " + caseId + " not found.");
    }

    private <T> T guard(java.util.function.Supplier<T> rule) {
        try {
            return rule.get();
        } catch (RepairRefused r) {
            throw OpsSupport.problem(r);
        }
    }

    private void checkText(String field, String text) {
        if (text != null && text.length() > props.maxText()) {
            throw ProblemException.validation(field, field + " must be at most " + props.maxText() + " characters");
        }
    }

    private static boolean isBlank(String s) {
        return s == null || s.isBlank();
    }

    private static String blankToNull(String s) {
        return isBlank(s) ? null : s.strip();
    }
}
