package com.horus.bap.payments.adapter.out.persistence;

import static com.horus.bap.payments.adapter.out.persistence.JdbcReturnStore.instant;
import static com.horus.bap.payments.adapter.out.persistence.JdbcReturnStore.ts;

import com.horus.bap.payments.application.port.out.MatchStore;
import com.horus.bap.payments.domain.model.ops.HubReport;
import com.horus.bap.payments.domain.model.ops.MatchEngine;
import com.horus.bap.payments.domain.model.ops.MatchItem;
import com.horus.bap.payments.domain.model.ops.MatchOutcome;
import com.horus.bap.payments.domain.model.ops.MatchRun;
import com.horus.bap.payments.domain.model.ops.StatusClass;
import com.horus.bap.payments.domain.model.v2.HubStatus;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.time.Instant;
import java.time.LocalDate;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.TreeMap;
import org.springframework.jdbc.core.simple.JdbcClient;
import tools.jackson.core.type.TypeReference;
import tools.jackson.databind.ObjectMapper;

/** Match runs and their lines (V47). */
public class JdbcMatchStore implements MatchStore {

    private static final TypeReference<Map<String, HubReport.ClassTotal>> TOTALS = new TypeReference<>() {
    };

    private final JdbcClient jdbc;
    private final ObjectMapper json;

    public JdbcMatchStore(JdbcClient jdbc, ObjectMapper json) {
        this.jdbc = jdbc;
        this.json = json;
    }

    @Override
    public List<MatchEngine.Ours> ordersSubmitted(String tenantId, Instant from, Instant to) {
        return jdbc.sql("""
                SELECT payment_id, end_to_end_id, status, currency, amount_minor, submitted_at, hub_reference FROM pay_order
                WHERE tenant_id = :t AND submitted_at >= :f AND submitted_at < :to AND end_to_end_id IS NOT NULL ORDER BY submitted_at, payment_id""")
                .param("t", tenantId).param("f", ts(from)).param("to", ts(to))
                .query((rs, n) -> new MatchEngine.Ours(rs.getString("payment_id"), rs.getString("end_to_end_id"), rs.getString("status"),
                        rs.getString("currency"), rs.getLong("amount_minor"), instant(rs, "submitted_at"), rs.getString("hub_reference"))).list();
    }

    @Override
    public Map<String, String> openRepairCases(String tenantId, List<String> paymentIds) {
        Map<String, String> out = new HashMap<>();
        if (paymentIds.isEmpty()) {
            return out;
        }
        jdbc.sql("SELECT payment_id, case_id FROM pay_repair_case WHERE tenant_id = :t AND payment_id IN (:ids) AND status <> 'DONE'")
                .param("t", tenantId).param("ids", paymentIds).query((rs, n) -> {
                    out.put(rs.getString("payment_id"), rs.getString("case_id"));
                    return null;
                }).list();
        return out;
    }

    @Override
    public Optional<MatchRun> findByMarker(String tenantId, LocalDate day, String dayStatus, Instant lastChangeAt, String oursFingerprint) {
        return jdbc.sql("""
                SELECT * FROM pay_match_run WHERE tenant_id = :t AND business_date = :d AND last_change_at IS NOT DISTINCT FROM CAST(:l AS timestamptz)
                  AND ours_fingerprint = :f AND day_status = :s""")
                .param("t", tenantId).param("d", day).param("s", dayStatus).param("l", ts(lastChangeAt)).param("f", oursFingerprint).query(this::run).optional();
    }

    @Override
    public Optional<MatchEngine.Prior> prior(String tenantId, LocalDate day) {
        Optional<MatchRun> latest = jdbc.sql("SELECT * FROM pay_match_run WHERE tenant_id = :t AND business_date = :d ORDER BY revision DESC LIMIT 1")
                .param("t", tenantId).param("d", day).query(this::run).optional();
        if (latest.isEmpty()) {
            return Optional.empty();
        }
        Map<String, StatusClass> byE2e = new HashMap<>();
        jdbc.sql("SELECT end_to_end_id, hub_class FROM pay_match_item WHERE tenant_id = :t AND run_id = :r AND hub_class IS NOT NULL")
                .param("t", tenantId).param("r", latest.get().runId()).query((rs, n) -> {
                    byE2e.put(rs.getString("end_to_end_id"), StatusClass.valueOf(rs.getString("hub_class")));
                    return null;
                }).list();
        return Optional.of(new MatchEngine.Prior(latest.get().dayStatus(), byE2e));
    }

    @Override
    public int nextRevision(String tenantId, LocalDate day) {
        return jdbc.sql("SELECT coalesce(max(revision), 0) + 1 FROM pay_match_run WHERE tenant_id = :t AND business_date = :d")
                .param("t", tenantId).param("d", day).query(Integer.class).single();
    }

    @Override
    public boolean insertRun(MatchRun r, List<MatchItem> items) {
        int n = jdbc.sql("""
                INSERT INTO pay_match_run (tenant_id, run_id, business_date, revision, day_status, cut_off_at, last_change_at, snapshot_id,
                    generated_at, our_count, hub_count, matched, mismatched, hub_only, ours_only_exceptions, ours_only_pending, changed_after_close,
                    totals_agree, difference_explained, settled_agrees, hub_totals, our_totals, totals_difference, ours_fingerprint, started_by,
                    created_at)
                VALUES (:t, :id, :d, :rev, :ds, :co, :lc, :sn, :g, :oc, :hc, :m, :mm, :ho, :oe, :op, :cac, :ta, :de, :sa, CAST(:ht AS jsonb),
                    CAST(:ot AS jsonb), CAST(:td AS jsonb), :fp, :by, :at)
                ON CONFLICT DO NOTHING""")
                .param("t", r.tenantId()).param("id", r.runId()).param("d", r.businessDate()).param("rev", r.revision()).param("ds", r.dayStatus())
                .param("co", ts(r.cutOffAt())).param("lc", ts(r.lastChangeAt())).param("sn", r.snapshotId()).param("g", ts(r.generatedAt()))
                .param("oc", r.ourCount()).param("hc", r.hubCount()).param("m", r.matched()).param("mm", r.mismatched()).param("ho", r.hubOnly())
                .param("oe", r.oursOnlyExceptions()).param("op", r.oursOnlyPending()).param("cac", r.changedAfterClose()).param("ta", r.totalsAgree())
                .param("de", r.differenceExplained()).param("sa", r.settledAgrees()).param("fp", r.oursFingerprint())
                .param("ht", write(r.hubTotals())).param("ot", write(r.ourTotals())).param("td", write(r.totalsDifference())).param("by", r.startedBy()).param("at", ts(r.createdAt()))
                .update();
        if (n == 0) {
            return false;
        }
        for (MatchItem i : items) {
            jdbc.sql("""
                    INSERT INTO pay_match_item (tenant_id, item_id, run_id, outcome, payment_id, end_to_end_id, hub_reference, our_status,
                        our_class, hub_status, hub_class, currency, amount_minor, hub_currency, hub_amount_minor, hub_status_at, classification,
                        detail, repair_case_id, money_case_id, needs_work)
                    VALUES (:t, :id, :r, :o, :p, :e, :hr, :os, :oc, :hs, :hc, :ccy, :amt, :hccy, :hamt, :hsa, :cl, :d, :rc, :mc, :nw)""")
                    .param("t", r.tenantId()).param("id", i.itemId()).param("r", r.runId()).param("o", i.outcome().name())
                    .param("p", i.paymentId()).param("e", i.endToEndId()).param("hr", i.hubReference()).param("os", i.ourStatus())
                    .param("oc", name(i.ourClass())).param("hs", i.hubStatus() == null ? null : i.hubStatus().name()).param("hc", name(i.hubClass()))
                    .param("ccy", i.currency()).param("amt", i.amountMinor()).param("hccy", i.hubCurrency()).param("hamt", i.hubAmountMinor()).param("hsa", ts(i.hubStatusAt())).param("cl", i.classification())
                    .param("d", i.detail()).param("rc", i.repairCaseId()).param("mc", i.moneyCaseId()).param("nw", i.needsWork()).update();
        }
        return true;
    }

    @Override
    public List<MatchRun> runs(String tenantId, LocalDate day, Instant afterAt, String afterId, int limit) {
        return jdbc.sql("""
                SELECT * FROM pay_match_run WHERE tenant_id = :t AND (CAST(:d AS date) IS NULL OR business_date = :d)
                  AND (CAST(:at AS timestamptz) IS NULL OR (created_at, run_id) < (CAST(:at AS timestamptz), :aid))
                ORDER BY created_at DESC, run_id DESC LIMIT :n""")
                .param("t", tenantId).param("d", day).param("at", ts(afterAt)).param("aid", afterId).param("n", limit).query(this::run).list();
    }

    @Override
    public Optional<MatchRun> findRun(String tenantId, String runId) {
        return jdbc.sql("SELECT * FROM pay_match_run WHERE tenant_id = :t AND run_id = :id").param("t", tenantId).param("id", runId)
                .query(this::run).optional();
    }

    @Override
    public List<MatchItem> items(String tenantId, String runId, MatchOutcome outcome, boolean needsWorkOnly, String afterId, int limit) {
        return jdbc.sql("""
                SELECT * FROM pay_match_item WHERE tenant_id = :t AND run_id = :r AND (CAST(:o AS text) IS NULL OR outcome = :o)
                  AND (NOT :nw OR needs_work) AND (CAST(:aid AS text) IS NULL OR item_id > :aid) ORDER BY item_id LIMIT :n""")
                .param("t", tenantId).param("r", runId).param("o", outcome == null ? null : outcome.name()).param("nw", needsWorkOnly)
                .param("aid", afterId).param("n", limit).query(JdbcMatchStore::item).list();
    }

    @Override
    public Optional<MatchItem> findItem(String tenantId, String itemId) {
        return jdbc.sql("SELECT * FROM pay_match_item WHERE tenant_id = :t AND item_id = :id").param("t", tenantId).param("id", itemId)
                .query(JdbcMatchStore::item).optional();
    }

    @Override
    public Optional<MatchItem> findItemForUpdate(String tenantId, String itemId) {
        return jdbc.sql("SELECT * FROM pay_match_item WHERE tenant_id = :t AND item_id = :id FOR UPDATE").param("t", tenantId).param("id", itemId)
                .query(JdbcMatchStore::item).optional();
    }

    @Override
    public void linkItem(String tenantId, String itemId, String repairCaseId, String moneyCaseId) {
        jdbc.sql("UPDATE pay_match_item SET repair_case_id = :r, money_case_id = :m WHERE tenant_id = :t AND item_id = :id")
                .param("t", tenantId).param("id", itemId).param("r", repairCaseId).param("m", moneyCaseId).update();
    }

    private String write(Map<StatusClass, HubReport.ClassTotal> totals) {
        Map<String, HubReport.ClassTotal> m = new TreeMap<>();
        totals.forEach((k, v) -> m.put(k.name(), v));
        return json.writeValueAsString(m);
    }

    private Map<StatusClass, HubReport.ClassTotal> read(String s) {
        Map<StatusClass, HubReport.ClassTotal> out = new java.util.EnumMap<>(StatusClass.class);
        json.readValue(s, TOTALS).forEach((k, v) -> out.put(StatusClass.valueOf(k), v));
        return out;
    }

    private MatchRun run(ResultSet rs, int n) throws SQLException {
        return new MatchRun(rs.getString("tenant_id"), rs.getString("run_id"), rs.getObject("business_date", LocalDate.class),
                rs.getInt("revision"), rs.getString("day_status"), instant(rs, "cut_off_at"), instant(rs, "last_change_at"),
                rs.getString("snapshot_id"), instant(rs, "generated_at"), rs.getInt("our_count"), rs.getInt("hub_count"), rs.getInt("matched"),
                rs.getInt("mismatched"), rs.getInt("hub_only"), rs.getInt("ours_only_exceptions"), rs.getInt("ours_only_pending"),
                rs.getInt("changed_after_close"), rs.getBoolean("totals_agree"), rs.getBoolean("difference_explained"), rs.getBoolean("settled_agrees"),
                read(rs.getString("hub_totals")), read(rs.getString("our_totals")), read(rs.getString("totals_difference")),
                rs.getString("ours_fingerprint"), rs.getString("started_by"), instant(rs, "created_at"));
    }

    private static MatchItem item(ResultSet rs, int n) throws SQLException {
        String hs = rs.getString("hub_status");
        long hubAmount = rs.getLong("hub_amount_minor");
        Long hubAmountMinor = rs.wasNull() ? null : hubAmount;
        return new MatchItem(rs.getString("item_id"), MatchOutcome.valueOf(rs.getString("outcome")), rs.getString("payment_id"),
                rs.getString("end_to_end_id"), rs.getString("hub_reference"), rs.getString("our_status"), cls(rs.getString("our_class")),
                hs == null ? null : HubStatus.valueOf(hs), cls(rs.getString("hub_class")), rs.getString("currency"), rs.getLong("amount_minor"),
                rs.getString("hub_currency"), hubAmountMinor, instant(rs, "hub_status_at"), rs.getString("classification"), rs.getString("detail"), rs.getString("repair_case_id"),
                rs.getString("money_case_id"));
    }

    private static String name(StatusClass c) {
        return c == null ? null : c.name();
    }

    private static StatusClass cls(String s) {
        return s == null ? null : StatusClass.valueOf(s);
    }
}
