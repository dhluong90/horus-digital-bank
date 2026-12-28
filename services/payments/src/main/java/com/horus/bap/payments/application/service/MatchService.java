package com.horus.bap.payments.application.service;

import com.horus.bap.commons.web.ProblemException;
import com.horus.bap.commons.web.Ulid;
import com.horus.bap.payments.application.port.in.MatchUseCase;
import com.horus.bap.payments.application.port.in.Paged;
import com.horus.bap.payments.application.port.in.RepairUseCase;
import com.horus.bap.payments.application.port.out.HubOrderReports;
import com.horus.bap.payments.application.port.out.MatchStore;
import com.horus.bap.payments.application.port.out.MoneyCaseStore;
import com.horus.bap.payments.application.port.out.OpsEvents;
import com.horus.bap.payments.application.port.out.RepairStore;
import com.horus.bap.payments.application.port.out.Transactions;
import com.horus.bap.payments.config.OpsProperties;
import com.horus.bap.payments.domain.model.ops.HubReport;
import com.horus.bap.payments.domain.model.ops.MatchEngine;
import com.horus.bap.payments.domain.model.ops.MatchItem;
import com.horus.bap.payments.domain.model.ops.MatchOutcome;
import com.horus.bap.payments.domain.model.ops.MatchRun;
import com.horus.bap.payments.domain.model.ops.MoneyCase;
import com.horus.bap.payments.domain.model.ops.OpsActor;
import com.horus.bap.payments.domain.model.ops.RepairCase;
import com.horus.bap.payments.domain.model.ops.StatusClass;
import java.time.Clock;
import java.time.Instant;
import java.time.LocalDate;
import java.time.ZoneId;
import java.util.List;
import java.util.Map;
import java.util.Optional;

/**
 * Matches our orders with the hub's daily report (#330). The hub's report is read in full outside any transaction; the comparison is pure;
 * the run and its items are stored in one transaction. Nothing here changes an order (D-126): a difference becomes work only when a maker
 * takes it into repair or opens a money case.
 */
public class MatchService implements MatchUseCase {

    private final MatchStore store;
    private final HubOrderReports reports;
    private final RepairUseCase repair;
    private final RepairStore repairStore;
    private final MoneyCaseStore moneyCases;
    private final OpsEvents events;
    private final Transactions tx;
    private final OpsProperties props;
    private final Clock clock;
    private final ZoneId businessZone;

    /** @param businessZone the zone of the tenant profile ({@code payments.business-zone}) whose midnight starts and ends a business day */
    public MatchService(MatchStore store, HubOrderReports reports, RepairUseCase repair, RepairStore repairStore, MoneyCaseStore moneyCases,
                        OpsEvents events, Transactions tx, OpsProperties props, Clock clock, ZoneId businessZone) {
        this.businessZone = businessZone;
        this.store = store;
        this.reports = reports;
        this.repair = repair;
        this.repairStore = repairStore;
        this.moneyCases = moneyCases;
        this.events = events;
        this.tx = tx;
        this.props = props;
        this.clock = clock;
    }

    @Override
    public RunResult run(String tenantId, LocalDate day, OpsActor actor) {
        OpsProperties.Match m = props.match();
        HubReport report;
        try {
            report = reports.read(tenantId, day, m.pageSize(), m.maxLines());
        } catch (HubOrderReports.NotSupported e) {
            throw ProblemException.unprocessable("CAPABILITY_NOT_SUPPORTED", "Not supported", e.getMessage());
        } catch (HubOrderReports.Incomplete e) {
            throw ProblemException.unavailable("HUB_REPORT_INCOMPLETE",
                    "The hub's report could not be read in full, so nothing was concluded. Run the match again. " + e.getMessage());
        }
        Instant from = day.atStartOfDay(businessZone).toInstant();
        Instant to = day.plusDays(1).atStartOfDay(businessZone).toInstant();
        List<MatchEngine.Ours> ours = store.ordersSubmitted(tenantId, from, to);
        String fingerprint = fingerprint(ours);
        Optional<MatchRun> same = store.findByMarker(tenantId, day, report.dayStatus(), report.lastChangeAt(), fingerprint);
        if (same.isPresent()) {
            return new RunResult(same.get(), false);
        }
        List<MatchItem> items = MatchEngine.compare(ours, report, m.oursOnlyGrace(), store.prior(tenantId, day).orElse(null));
        Map<String, String> cases = store.openRepairCases(tenantId, items.stream().map(MatchItem::paymentId).filter(java.util.Objects::nonNull).toList());
        items = items.stream().map(i -> i.paymentId() != null && cases.containsKey(i.paymentId()) ? i.withLinks(cases.get(i.paymentId()), null) : i).toList();
        var ourTotals = MatchEngine.totalsOf(ours);
        var difference = MatchEngine.difference(ourTotals, report.totals());
        // The hub's own lines must carry its declared totals too, else a lost page hides inside the difference.
        boolean hubIntact = MatchEngine.tie(report.totals(), MatchEngine.totalsOfLines(report.lines())) && report.orderCount() == report.lines().size();
        boolean explained = hubIntact && MatchEngine.explained(ourTotals, report.totals(), items);
        HubReport.ClassTotal settled = difference.get(StatusClass.SETTLED);
        boolean settledAgrees = settled.count() == 0 && settled.minorByCurrency().values().stream().allMatch(v -> v == 0);
        int changedAfterClose = (int) items.stream().filter(i -> i.classification() != null && i.classification().endsWith("_AFTER_CLOSE")
                || MatchEngine.LATE_ITEM.equals(i.classification())).count();
        Instant now = clock.instant();
        MatchRun run = new MatchRun(tenantId, Ulid.prefixed("mrn"), day, 0, report.dayStatus(), report.cutOffAt(), report.lastChangeAt(),
                report.snapshotId(), report.generatedAt(), ours.size(), report.lines().size(), count(items, MatchOutcome.MATCHED),
                count(items, MatchOutcome.MISMATCH), count(items, MatchOutcome.HUB_ONLY),
                (int) items.stream().filter(i -> i.outcome() == MatchOutcome.OURS_ONLY && MatchItem.EXCEPTION.equals(i.classification())).count(),
                (int) items.stream().filter(i -> i.outcome() == MatchOutcome.OURS_ONLY && !MatchItem.EXCEPTION.equals(i.classification())).count(),
                changedAfterClose, MatchEngine.isZero(difference), explained, settledAgrees, report.totals(), ourTotals, difference, fingerprint,
                actor.id(), now);
        List<MatchItem> toStore = items;
        return tx.inTransaction(() -> {
            MatchRun withRevision = withRevision(run, store.nextRevision(tenantId, day));
            if (!store.insertRun(withRevision, toStore)) {
                return new RunResult(store.findByMarker(tenantId, day, report.dayStatus(), report.lastChangeAt(), fingerprint).orElseThrow(), false);
            }
            moneyCases.audit(tenantId, "RUN_STARTED", withRevision.runId(), actor.id(), actor.name(), actor.roleName(),
                    day + " revision " + withRevision.revision() + ", " + withRevision.mismatched() + " mismatched, " + withRevision.hubOnly() + " hub-only", now);
            events.matchCompleted(withRevision, null);
            return new RunResult(withRevision, true);
        });
    }

    /** A hash of our side of the day (order, status, currency, amount): a repair applied later makes a different run of the same hub report. */
    private static String fingerprint(List<MatchEngine.Ours> ours) {
        StringBuilder sb = new StringBuilder();
        ours.stream().sorted(java.util.Comparator.comparing(MatchEngine.Ours::paymentId)).forEach(o -> sb.append(o.paymentId()).append('|')
                .append(o.status()).append('|').append(o.currency()).append('|').append(o.amountMinor()).append('\n'));
        try {
            return java.util.HexFormat.of().formatHex(java.security.MessageDigest.getInstance("SHA-256")
                    .digest(sb.toString().getBytes(java.nio.charset.StandardCharsets.UTF_8)));
        } catch (java.security.NoSuchAlgorithmException e) {
            throw new IllegalStateException(e);
        }
    }

    private static MatchRun withRevision(MatchRun r, int revision) {
        return new MatchRun(r.tenantId(), r.runId(), r.businessDate(), revision, r.dayStatus(), r.cutOffAt(), r.lastChangeAt(), r.snapshotId(),
                r.generatedAt(), r.ourCount(), r.hubCount(), r.matched(), r.mismatched(), r.hubOnly(), r.oursOnlyExceptions(), r.oursOnlyPending(),
                r.changedAfterClose(), r.totalsAgree(), r.differenceExplained(), r.settledAgrees(), r.hubTotals(), r.ourTotals(), r.totalsDifference(),
                r.oursFingerprint(), r.startedBy(), r.createdAt());
    }

    private static int count(List<MatchItem> items, MatchOutcome o) {
        return (int) items.stream().filter(i -> i.outcome() == o).count();
    }

    @Override
    public Paged<MatchRun> runs(String tenantId, LocalDate day, String cursor, int limit) {
        int n = OpsSupport.limit(limit, props.search().defaultLimit(), props.search().maxLimit());
        OpsSupport.Position after = OpsSupport.decode(cursor);
        List<MatchRun> rows = store.runs(tenantId, day, after == null ? null : after.at(), after == null ? null : after.id(), n + 1);
        if (rows.size() <= n) {
            return new Paged<>(rows, null);
        }
        List<MatchRun> page = rows.subList(0, n);
        return new Paged<>(page, OpsSupport.encode(page.get(n - 1).createdAt(), page.get(n - 1).runId()));
    }

    @Override
    public MatchRun run(String tenantId, String runId) {
        return store.findRun(tenantId, runId).orElseThrow(() -> ProblemException.notFound("MATCH_RUN_NOT_FOUND", "Match run " + runId + " not found."));
    }

    @Override
    public Paged<MatchItem> items(String tenantId, String runId, MatchOutcome outcome, boolean needsWorkOnly, String cursor, int limit) {
        run(tenantId, runId);
        int n = OpsSupport.limit(limit, props.search().defaultLimit(), props.search().maxLimit());
        OpsSupport.Position after = OpsSupport.decode(cursor);
        List<MatchItem> rows = store.items(tenantId, runId, outcome, needsWorkOnly, after == null ? null : after.id(), n + 1);
        if (rows.size() <= n) {
            return new Paged<>(rows, null);
        }
        List<MatchItem> page = rows.subList(0, n);
        return new Paged<>(page, OpsSupport.encode(Instant.EPOCH, page.get(n - 1).itemId()));
    }

    @Override
    public Linked openRepair(String tenantId, String itemId, OpsActor actor, String correlationId) {
        MatchItem item = store.findItem(tenantId, itemId).orElseThrow(() -> itemNotFound(itemId));
        if (item.paymentId() == null) {
            throw ProblemException.unprocessable("NO_ORDER_TO_REPAIR", "No order to repair",
                    "The hub holds this order and we do not; open a money case instead (D-127).");
        }
        if (!item.needsWork()) {
            throw ProblemException.conflict("MATCH_ITEM_NEEDS_NO_WORK", "This line agrees or is expected; there is nothing to repair.");
        }
        RepairCase c = repair.open(new RepairUseCase.Open(tenantId, item.paymentId(), props.repair().matchKind(), "MATCH_" + item.outcome(),
                item.detail(), correlationId));
        MatchItem linked = tx.inTransaction(() -> {
            MatchItem locked = store.findItemForUpdate(tenantId, itemId).orElseThrow(() -> itemNotFound(itemId));
            store.linkItem(tenantId, itemId, c.caseId(), locked.moneyCaseId());
            return locked.withLinks(c.caseId(), locked.moneyCaseId());
        });
        return new Linked(linked, c, null);
    }

    @Override
    public Linked openMoneyCase(String tenantId, String itemId, OpsActor actor, String note, String correlationId) {
        MatchItem item = store.findItem(tenantId, itemId).orElseThrow(() -> itemNotFound(itemId));
        if (item.outcome() != MatchOutcome.HUB_ONLY) {
            throw ProblemException.unprocessable("NOT_HUB_ONLY", "Not a hub-only order", "A money case is for an order only the hub holds.");
        }
        if (note != null && note.length() > props.repair().maxText()) {
            throw ProblemException.validation("note", "note must be at most " + props.repair().maxText() + " characters");
        }
        OpsProperties.MoneyCase mc = props.moneyCase();
        return tx.inTransaction(() -> {
            MatchItem locked = store.findItemForUpdate(tenantId, itemId).orElseThrow(() -> itemNotFound(itemId));
            Instant now = clock.instant();
            MoneyCaseStore.Stored stored = moneyCases.insertOnce(new MoneyCase(tenantId, Ulid.prefixed("mny"), MoneyCase.Source.MATCH, itemId, null,
                    locked.hubReference(), locked.currency(), locked.amountMinor(), mc.owner(), mc.financeInvolved(), now.plus(mc.due()),
                    props.match().hubOnlyRaisesSecurity(), note == null || note.isBlank() ? locked.detail() : note.strip(), actor.id(), actor.name(),
                    now));
            MoneyCase made = stored.moneyCase();
            store.linkItem(tenantId, itemId, locked.repairCaseId(), made.moneyCaseId());
            // Only the call that stored the case raises it. A timestamp cannot tell: the database keeps microseconds, the clock nanoseconds.
            if (stored.inserted()) {
                moneyCases.audit(tenantId, "MONEY_CASE_RAISED", made.moneyCaseId(), actor.id(), actor.name(), actor.roleName(),
                        "from match item " + itemId, now);
                events.moneyCaseRaised(made, correlationId);
            }
            return new Linked(locked.withLinks(locked.repairCaseId(), made.moneyCaseId()), null, made);
        });
    }

    @Override
    public Paged<MoneyCase> moneyCases(String tenantId, String cursor, int limit) {
        int n = OpsSupport.limit(limit, props.search().defaultLimit(), props.search().maxLimit());
        OpsSupport.Position after = OpsSupport.decode(cursor);
        List<MoneyCase> rows = moneyCases.list(tenantId, after == null ? null : after.at(), after == null ? null : after.id(), n + 1);
        if (rows.size() <= n) {
            return new Paged<>(rows, null);
        }
        List<MoneyCase> page = rows.subList(0, n);
        return new Paged<>(page, OpsSupport.encode(page.get(n - 1).createdAt(), page.get(n - 1).moneyCaseId()));
    }

    private static ProblemException itemNotFound(String id) {
        return ProblemException.notFound("MATCH_ITEM_NOT_FOUND", "Match item " + id + " not found.");
    }
}
