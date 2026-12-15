package com.horus.bap.payments.adapter.out.persistence;

import com.horus.bap.commons.money.Money;
import com.horus.bap.payments.application.port.out.CallBackHoldStore;
import com.horus.bap.payments.domain.model.CallBackHold;
import com.horus.bap.payments.domain.model.CallBackHold.Status;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.sql.Timestamp;
import java.time.Instant;
import java.util.Arrays;
import java.util.List;
import java.util.Optional;
import org.springframework.jdbc.core.simple.JdbcClient;

/** {@code pay_callback_hold} and its append-only audit table {@code pay_callback_hold_audit} (V26). A change and its audit row share one statement. */
public class JdbcCallBackHoldStore implements CallBackHoldStore {

    private final JdbcClient jdbc;

    public JdbcCallBackHoldStore(JdbcClient jdbc) {
        this.jdbc = jdbc;
    }

    @Override
    public boolean insert(CallBackHold h, String actor) {
        return jdbc.sql("""
                WITH ins AS (
                INSERT INTO pay_callback_hold (tenant_id, payment_id, party_id, reservation_id, currency, amount_minor, score, signals,
                    status, held_at, call_back_by, hold_expires_at)
                VALUES (:t, :p, :party, :res, :ccy, :amt, :score, :signals, 'HELD', :held, :cb, :exp)
                ON CONFLICT DO NOTHING RETURNING tenant_id, payment_id)
                INSERT INTO pay_callback_hold_audit (tenant_id, payment_id, action, actor, detail, at)
                SELECT tenant_id, payment_id, 'HELD', :actor, :detail, :held FROM ins""")
                .param("t", h.tenantId()).param("p", h.paymentId()).param("party", h.partyId()).param("res", h.reservationId())
                .param("ccy", h.amount().currency().getCurrencyCode()).param("amt", h.amount().minorUnits()).param("score", h.score())
                .param("signals", String.join(",", h.signals())).param("held", ts(h.heldAt())).param("cb", ts(h.callBackBy()))
                .param("exp", ts(h.holdExpiresAt())).param("actor", actor)
                .param("detail", "score " + h.score() + (h.signals().isEmpty() ? "" : "; " + String.join(",", h.signals())))
                .update() == 1;
    }

    @Override
    public Optional<CallBackHold> find(String tenantId, String paymentId) {
        return jdbc.sql("SELECT * FROM pay_callback_hold WHERE tenant_id = :t AND payment_id = :p")
                .param("t", tenantId).param("p", paymentId).query(JdbcCallBackHoldStore::map).optional();
    }

    @Override
    public Optional<CallBackHold> findForUpdate(String tenantId, String paymentId) {
        return jdbc.sql("SELECT * FROM pay_callback_hold WHERE tenant_id = :t AND payment_id = :p FOR UPDATE")
                .param("t", tenantId).param("p", paymentId).query(JdbcCallBackHoldStore::map).optional();
    }

    @Override
    public List<CallBackHold> list(String tenantId, Status status, int limit) {
        return jdbc.sql("""
                SELECT * FROM pay_callback_hold WHERE tenant_id = :t AND (CAST(:s AS text) IS NULL OR status = :s)
                ORDER BY held_at, payment_id LIMIT :n""")
                .param("t", tenantId).param("s", status == null ? null : status.name()).param("n", limit)
                .query(JdbcCallBackHoldStore::map).list();
    }

    @Override
    public Instant now() {
        return jdbc.sql("SELECT clock_timestamp()").query(java.sql.Timestamp.class).single().toInstant();
    }

    @Override
    public List<CallBackHold> findDue(Instant now, int limit) {
        return jdbc.sql("SELECT * FROM pay_callback_hold WHERE status = 'HELD' AND hold_expires_at <= :now ORDER BY hold_expires_at LIMIT :n")
                .param("now", ts(now)).param("n", limit).query(JdbcCallBackHoldStore::map).list();
    }

    @Override
    public boolean decide(CallBackHold d, String actor, String detail) {
        return jdbc.sql("""
                WITH upd AS (
                UPDATE pay_callback_hold SET status = :s, decided_at = :at, decided_by = :actor, decision_reason = :reason
                 WHERE tenant_id = :t AND payment_id = :p AND status = 'HELD' RETURNING tenant_id, payment_id)
                INSERT INTO pay_callback_hold_audit (tenant_id, payment_id, action, actor, detail, at)
                SELECT tenant_id, payment_id, :s, :actor, :reason, :at FROM upd""")
                .param("s", d.status().name()).param("at", ts(d.decidedAt())).param("actor", actor).param("reason", detail)
                .param("t", d.tenantId()).param("p", d.paymentId()).update() == 1;
    }

    private static CallBackHold map(ResultSet rs, int n) throws SQLException {
        String signals = rs.getString("signals");
        return new CallBackHold(rs.getString("tenant_id"), rs.getString("payment_id"), rs.getString("party_id"),
                rs.getString("reservation_id"), Money.ofMinor(rs.getString("currency").trim(), rs.getLong("amount_minor")),
                rs.getInt("score"), signals == null || signals.isBlank() ? List.of() : Arrays.asList(signals.split(",")),
                Status.valueOf(rs.getString("status")), rs.getTimestamp("held_at").toInstant(),
                rs.getTimestamp("call_back_by").toInstant(), rs.getTimestamp("hold_expires_at").toInstant(),
                instant(rs.getTimestamp("decided_at")), rs.getString("decided_by"), rs.getString("decision_reason"));
    }

    private static Instant instant(Timestamp t) {
        return t == null ? null : t.toInstant();
    }

    private static Timestamp ts(Instant i) {
        return i == null ? null : Timestamp.from(i);
    }
}
