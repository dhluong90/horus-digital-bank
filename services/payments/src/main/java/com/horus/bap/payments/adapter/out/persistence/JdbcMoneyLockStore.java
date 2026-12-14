package com.horus.bap.payments.adapter.out.persistence;

import com.horus.bap.commons.money.Money;
import com.horus.bap.payments.application.port.out.MoneyLockStore;
import com.horus.bap.payments.domain.model.MoneyLock;
import com.horus.bap.payments.domain.model.MoneyLock.Status;
import com.horus.bap.payments.domain.model.MoneyLockAudit;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.sql.Timestamp;
import java.time.Duration;
import java.time.Instant;
import java.util.List;
import java.util.Optional;
import org.springframework.jdbc.core.simple.JdbcClient;

public class JdbcMoneyLockStore implements MoneyLockStore {

    private final JdbcClient jdbc;

    public JdbcMoneyLockStore(JdbcClient jdbc) {
        this.jdbc = jdbc;
    }

    @Override
    public boolean insert(MoneyLock l) {
        return jdbc.sql("""
                INSERT INTO pay_money_lock (tenant_id, lock_id, party_id, account_id, currency, amount_minor, status, locked_at)
                VALUES (:t, :id, :p, :acc, :ccy, :amt, 'PLACING', :at) ON CONFLICT DO NOTHING""")
                .param("t", l.tenantId()).param("id", l.lockId()).param("p", l.partyId()).param("acc", l.accountId())
                .param("ccy", l.amount().currency().getCurrencyCode()).param("amt", l.amount().minorUnits())
                .param("at", ts(l.lockedAt())).update() == 1;
    }

    @Override
    public Optional<MoneyLock> find(String tenantId, String partyId, String lockId) {
        return jdbc.sql("SELECT * FROM pay_money_lock WHERE tenant_id = :t AND party_id = :p AND lock_id = :id")
                .param("t", tenantId).param("p", partyId).param("id", lockId).query(JdbcMoneyLockStore::map).optional();
    }

    @Override
    public Optional<MoneyLock> openOnAccount(String tenantId, String accountId) {
        return jdbc.sql("SELECT * FROM pay_money_lock WHERE tenant_id = :t AND account_id = :a AND status <> 'RELEASED'")
                .param("t", tenantId).param("a", accountId).query(JdbcMoneyLockStore::map).optional();
    }

    @Override
    public List<MoneyLock> active(String tenantId, String partyId) {
        return jdbc.sql("""
                SELECT * FROM pay_money_lock WHERE tenant_id = :t AND party_id = :p AND status IN ('LOCKED', 'UNLOCKING')
                ORDER BY locked_at, lock_id""")
                .param("t", tenantId).param("p", partyId).query(JdbcMoneyLockStore::map).list();
    }

    @Override
    public boolean update(MoneyLock l, Status expected) {
        return jdbc.sql("""
                UPDATE pay_money_lock SET status = :s, core_lien_id = :lien, unlock_requested_at = :req, unlock_at = :unlock,
                    unlock_auth_ref = :ref, unlock_auth_method = :method, released_at = :rel, claim_until = NULL
                WHERE tenant_id = :t AND lock_id = :id AND status = :expected""")
                .param("s", l.status().name()).param("lien", l.coreLienId()).param("req", ts(l.unlockRequestedAt()))
                .param("unlock", ts(l.unlockAt())).param("ref", l.unlockAuthRef()).param("method", l.unlockAuthMethod())
                .param("rel", ts(l.releasedAt())).param("t", l.tenantId()).param("id", l.lockId()).param("expected", expected.name())
                .update() == 1;
    }

    @Override
    public void deletePlacing(String tenantId, String lockId) {
        jdbc.sql("DELETE FROM pay_money_lock WHERE tenant_id = :t AND lock_id = :id AND status = 'PLACING'")
                .param("t", tenantId).param("id", lockId).update();
    }

    @Override
    public boolean useStepUp(String tenantId, String authorisationRef, String lockId, Instant at) {
        return jdbc.sql("""
                INSERT INTO pay_step_up_use (tenant_id, authorisation_ref, payment_id, used_at)
                VALUES (:t, :ref, :id, :at) ON CONFLICT DO NOTHING""")
                .param("t", tenantId).param("ref", authorisationRef).param("id", lockId).param("at", ts(at)).update() == 1;
    }

    @Override
    public void audit(MoneyLockAudit a) {
        jdbc.sql("""
                INSERT INTO pay_money_lock_audit (tenant_id, lock_id, action, actor, authorisation_ref, auth_method, detail, at)
                VALUES (:t, :id, :action, :actor, :ref, :method, :detail, :at)""")
                .param("t", a.tenantId()).param("id", a.lockId()).param("action", a.action().name()).param("actor", a.actor())
                .param("ref", a.authorisationRef()).param("method", a.authMethod()).param("detail", a.detail()).param("at", ts(a.at()))
                .update();
    }

    @Override
    public boolean auditOnce(MoneyLockAudit a) {
        return jdbc.sql("""
                INSERT INTO pay_money_lock_audit (tenant_id, lock_id, action, actor, authorisation_ref, auth_method, detail, at)
                SELECT :t, :id, :action, :actor, :ref, :method, :detail, :at
                WHERE NOT EXISTS (SELECT 1 FROM pay_money_lock_audit WHERE tenant_id = :t AND lock_id = :id AND action = :action)""")
                .param("t", a.tenantId()).param("id", a.lockId()).param("action", a.action().name()).param("actor", a.actor())
                .param("ref", a.authorisationRef()).param("method", a.authMethod()).param("detail", a.detail()).param("at", ts(a.at()))
                .update() == 1;
    }

    @Override
    public boolean cancelUnlockBeforeDue(MoneyLock l) {
        return jdbc.sql("""
                UPDATE pay_money_lock SET status = :s, core_lien_id = :lien, unlock_requested_at = NULL, unlock_at = NULL,
                    unlock_auth_ref = NULL, unlock_auth_method = NULL, released_at = NULL, claim_until = NULL
                WHERE tenant_id = :t AND lock_id = :id AND status = 'UNLOCKING' AND unlock_at > now()""")
                .param("s", l.status().name()).param("lien", l.coreLienId()).param("t", l.tenantId()).param("id", l.lockId())
                .update() == 1;
    }

    @Override
    public List<MoneyLock> claimDue(Duration lease, int limit) {
        return jdbc.sql("""
                WITH due AS (
                    SELECT tenant_id, lock_id FROM pay_money_lock
                    WHERE status = 'UNLOCKING' AND unlock_at <= now() AND (claim_until IS NULL OR claim_until < now())
                    ORDER BY unlock_at LIMIT :limit FOR UPDATE SKIP LOCKED)
                UPDATE pay_money_lock l SET claim_until = now() + make_interval(secs => :secs) FROM due
                WHERE l.tenant_id = due.tenant_id AND l.lock_id = due.lock_id
                RETURNING l.*""")
                .param("secs", lease.toMillis() / 1000.0).param("limit", limit).query(JdbcMoneyLockStore::map).list();
    }

    @Override
    public Optional<MoneyLock> lockDueForRelease(String tenantId, String lockId) {
        return jdbc.sql("""
                SELECT * FROM pay_money_lock
                WHERE tenant_id = :t AND lock_id = :id AND status = 'UNLOCKING' AND unlock_at <= now() FOR UPDATE""")
                .param("t", tenantId).param("id", lockId).query(JdbcMoneyLockStore::map).optional();
    }

    @Override
    public List<MoneyLock> claimStalePlacing(Duration age, Duration lease, int limit) {
        return jdbc.sql("""
                WITH stale AS (
                    SELECT tenant_id, lock_id FROM pay_money_lock
                    WHERE status = 'PLACING' AND locked_at < now() - make_interval(secs => :age)
                      AND (claim_until IS NULL OR claim_until < now())
                    ORDER BY locked_at LIMIT :limit FOR UPDATE SKIP LOCKED)
                UPDATE pay_money_lock l SET claim_until = now() + make_interval(secs => :secs) FROM stale
                WHERE l.tenant_id = stale.tenant_id AND l.lock_id = stale.lock_id
                RETURNING l.*""")
                .param("age", age.toMillis() / 1000.0).param("secs", lease.toMillis() / 1000.0).param("limit", limit)
                .query(JdbcMoneyLockStore::map).list();
    }

    private static Timestamp ts(Instant i) {
        return i == null ? null : Timestamp.from(i);
    }

    private static Instant instant(ResultSet rs, String column) throws SQLException {
        Timestamp t = rs.getTimestamp(column);
        return t == null ? null : t.toInstant();
    }

    private static MoneyLock map(ResultSet rs, int n) throws SQLException {
        return new MoneyLock(rs.getString("tenant_id"), rs.getString("lock_id"), rs.getString("party_id"), rs.getString("account_id"),
                Money.ofMinor(rs.getString("currency"), rs.getLong("amount_minor")), Status.valueOf(rs.getString("status")),
                rs.getString("core_lien_id"), instant(rs, "locked_at"), instant(rs, "unlock_requested_at"), instant(rs, "unlock_at"),
                rs.getString("unlock_auth_ref"), rs.getString("unlock_auth_method"), instant(rs, "released_at"));
    }
}
