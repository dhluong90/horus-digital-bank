package com.horus.bap.payments.application.service;

import com.horus.bap.commons.web.ProblemException;
import com.horus.bap.payments.application.port.in.Paged;
import com.horus.bap.payments.application.port.in.TraceUseCase;
import com.horus.bap.payments.application.port.out.TraceStore;
import com.horus.bap.payments.application.port.out.Transactions;
import com.horus.bap.payments.config.OpsProperties;
import com.horus.bap.payments.domain.model.HolderNameMask;
import com.horus.bap.payments.domain.model.ops.OpsActor;
import com.horus.bap.payments.domain.model.ops.OpsRole;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.time.Clock;
import java.time.Instant;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.HexFormat;
import java.util.List;
import java.util.Map;
import java.util.TreeMap;

/** Search and trace of a payment for operations (#329). Reads only; its one write is the audit of who opened or exported a trace (D-128). */
public class TraceService implements TraceUseCase {

    private final TraceStore store;
    private final Transactions tx;
    private final OpsProperties props;
    private final Clock clock;
    private final MaskedPayees payees;

    public TraceService(TraceStore store, Transactions tx, OpsProperties props, Clock clock, MaskedPayees payees) {
        this.store = store;
        this.tx = tx;
        this.props = props;
        this.clock = clock;
        this.payees = payees;
    }

    @Override
    public Paged<Hit> search(String tenantId, SearchQuery q, String cursor, int limit) {
        int n = OpsSupport.limit(limit, props.search().defaultLimit(), props.search().maxLimit());
        if (q.from() != null && q.to() != null && q.to().isBefore(q.from())) {
            throw ProblemException.validation("to", "to must not be before from");
        }
        OpsSupport.Position after = OpsSupport.decode(cursor);
        List<TraceStore.OrderRow> rows = store.search(tenantId, q, after == null ? null : after.at(), after == null ? null : after.id(), n + 1);
        List<TraceStore.OrderRow> page = rows.size() > n ? rows.subList(0, n) : rows;
        Map<String, String> names = payees.of(tenantId, page.stream().map(TraceStore.OrderRow::paymentId).toList());
        List<Hit> hits = page.stream().map(r -> new Hit(r.paymentId(), r.paymentType(), r.partyId(), r.status(), r.currency(), r.amountMinor(),
                r.endToEndId(), r.hubReference(), HolderNameMask.mask(r.debtorName()), names.get(r.paymentId()), r.createdAt(),
                r.repairCaseId())).toList();
        String next = rows.size() > n ? OpsSupport.encode(page.get(n - 1).createdAt(), page.get(n - 1).paymentId()) : null;
        return new Paged<>(hits, next);
    }

    @Override
    public Trace trace(String tenantId, String paymentId, OpsActor actor) {
        Trace t = build(tenantId, paymentId, TraceNotes.onScreen(actor));
        tx.inTransaction(() -> {
            store.opsAudit(tenantId, "OPENED_TRACE", paymentId, actor.id(), actor.name(), role(actor), null, false, null, clock.instant());
            return null;
        });
        return t;
    }

    @Override
    public Evidence exportEvidence(String tenantId, String paymentId, OpsActor actor, String reason, boolean unmasked) {
        OpsProperties.Evidence e = props.evidence();
        String why = reason == null ? "" : reason.strip();
        if (why.length() < e.minReason() || why.length() > e.maxReason()) {
            throw ProblemException.validation("reason", "reason must be " + e.minReason() + " to " + e.maxReason() + " characters");
        }
        if (unmasked && !actor.has(OpsRole.CHECKER)) {
            throw new ProblemException(403, "UNMASKED_EXPORT_FORBIDDEN", "Forbidden", "Only a checker may export unmasked names.");
        }
        Trace t = build(tenantId, paymentId, TraceNotes.inFile(unmasked));
        Instant now = clock.instant();
        String fingerprint = fingerprint(t);
        tx.inTransaction(() -> {
            store.opsAudit(tenantId, "EXPORTED_EVIDENCE", paymentId, actor.id(), actor.name(), role(actor), why, unmasked, fingerprint, now);
            return null;
        });
        return new Evidence(paymentId + e.fileSuffix(), e.notice(), paymentId, now, actor.id(), role(actor), why, unmasked, t, fingerprint);
    }

    @Override
    public boolean recordDecision(RuleDecision d) {
        if (!store.orderExists(d.tenantId(), d.paymentId())) {
            throw ProblemException.notFound("PAYMENT_NOT_FOUND", "Payment order " + d.paymentId() + " not found.");
        }
        return tx.inTransaction(() -> store.insertDecision(d, com.horus.bap.commons.web.Ulid.prefixed("rdc")));
    }

    private Trace build(String tenantId, String paymentId, TraceNotes reader) {
        TraceStore.OrderRow o = store.order(tenantId, paymentId)
                .orElseThrow(() -> ProblemException.notFound("PAYMENT_NOT_FOUND", "Payment order " + paymentId + " not found."));
        List<Step> steps = new ArrayList<>();
        Map<String, Object> created = new TreeMap<>();
        created.put("paymentType", o.paymentType());
        created.put("debtorName", reader.names() ? o.debtorName() : HolderNameMask.mask(o.debtorName()));
        created.put("creditorName", reader.names() && o.creditorName() != null ? o.creditorName() : payees.of(tenantId, paymentId));
        Step createdStep = new Step(o.createdAt(), "PROCESS", "Order created", null, created);
        for (TraceStore.OrderEvent ev : store.orderEvents(tenantId, paymentId)) {
            Map<String, Object> d = new TreeMap<>();
            put(d, "status", ev.status());
            put(d, "previousStatus", ev.previousStatus());
            put(d, "reasonCode", ev.reasonCode());
            put(d, "hubStatus", ev.hubStatus());
            put(d, "hubReference", ev.hubReference());
            steps.add(new Step(ev.at(), "PROCESS", ev.type(), null, d));
        }
        for (RuleDecision r : store.decisions(tenantId, paymentId)) {
            Map<String, Object> d = new TreeMap<>();
            d.put("stage", r.stage());
            d.put("ruleSet", r.ruleSet());
            d.put("ruleSetVersion", r.ruleSetVersion());
            boolean result = reader.showsResultOf(r.stage());
            if (result) {
                d.put("outcome", r.outcome());
            }
            if (reader.showsRuleOf(r.stage())) {
                put(d, "ruleId", r.ruleId());
                put(d, "summary", r.summary());
            }
            put(d, "publishedAt", r.publishedAt() == null ? null : r.publishedAt().toString());
            steps.add(new Step(r.decidedAt(), "RULE", result ? r.stage() + ": " + r.outcome() : r.stage(), null, d));
        }
        if (o.submittedAt() != null) {
            Map<String, Object> d = new TreeMap<>();
            put(d, "submissionState", o.submissionState());
            put(d, "endToEndId", o.endToEndId());
            put(d, "uetr", o.uetr());
            steps.add(new Step(o.submittedAt(), "HUB", "Handed to the hub", null, d));
        }
        for (TraceStore.HubInboxRow h : store.hubInbox(tenantId, paymentId)) {
            Map<String, Object> d = new TreeMap<>();
            put(d, "hubReference", o.hubReference());
            steps.add(new Step(h.receivedAt(), "HUB", "Hub event " + h.eventType(), null, d));
        }
        for (TraceStore.AuditRow a : store.audit(tenantId, paymentId)) {
            Map<String, Object> d = new TreeMap<>();
            d.put("trail", a.source());
            put(d, "role", a.role());
            put(d, "detail", reader.detail(a));
            steps.add(new Step(a.at(), "AUDIT", a.action(), a.actor(), d));
        }
        // The order is created before anything happens to it, so its step leads the list. It is the step built above, kept by reference
        // (an audit step with the same title stays where its time puts it). Every time shown is the stored one; the others are in time order.
        steps.sort(Comparator.comparing(Step::at, Comparator.nullsLast(Comparator.naturalOrder())));
        steps.add(0, createdStep);
        return new Trace(paymentId, o.status(), o.currency(), o.amountMinor(), o.hubReference(), List.copyOf(steps));
    }

    private static void put(Map<String, Object> m, String k, Object v) {
        if (v != null) {
            m.put(k, v);
        }
    }

    private static String role(OpsActor a) {
        return a.roleName();
    }

    private static String fingerprint(Trace t) {
        StringBuilder sb = new StringBuilder(t.paymentId()).append('|').append(t.status()).append('|').append(t.amountMinor());
        for (Step s : t.steps()) {
            sb.append('\n').append(s.at()).append('|').append(s.kind()).append('|').append(s.title()).append('|').append(s.actor()).append('|')
                    .append(s.detail());
        }
        try {
            return HexFormat.of().formatHex(MessageDigest.getInstance("SHA-256").digest(sb.toString().getBytes(StandardCharsets.UTF_8)));
        } catch (NoSuchAlgorithmException e) {
            throw new IllegalStateException(e);
        }
    }
}
