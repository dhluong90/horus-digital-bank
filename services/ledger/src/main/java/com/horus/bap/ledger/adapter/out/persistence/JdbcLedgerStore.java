package com.horus.bap.ledger.adapter.out.persistence;

import com.horus.bap.commons.money.Money;
import com.horus.bap.ledger.application.port.out.LedgerStore;
import com.horus.bap.ledger.domain.model.Account;
import com.horus.bap.ledger.domain.model.Direction;
import com.horus.bap.ledger.domain.model.Hold;
import com.horus.bap.ledger.domain.model.HoldAuditEntry;
import com.horus.bap.ledger.domain.model.HoldState;
import com.horus.bap.ledger.domain.model.HoldType;
import com.horus.bap.ledger.domain.model.Journal;
import com.horus.bap.ledger.domain.model.JournalLine;
import com.horus.bap.ledger.domain.model.PostingScheme;
import com.horus.bap.ledger.domain.model.TenantPolicy;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.sql.Time;
import java.sql.Timestamp;
import java.time.Instant;
import java.util.List;
import java.util.Optional;
import org.springframework.jdbc.core.simple.JdbcClient;

public class JdbcLedgerStore implements LedgerStore {

    private final JdbcClient jdbc;

    public JdbcLedgerStore(JdbcClient jdbc) {
        this.jdbc = jdbc;
    }

    private static final String ACCOUNT_SELECT = """
            SELECT a.*, l.daily_limit_minor, l.per_tx_limit_minor, l.currency AS limit_currency
            FROM led_account a
            LEFT JOIN led_account_limit l ON a.tenant_id = l.tenant_id AND a.account_id = l.account_id
            """;

    @Override
    public List<Account> accountsOfParty(String tenantId, String partyId) {
        return jdbc.sql(ACCOUNT_SELECT + " WHERE a.tenant_id = ? AND a.party_id = ? ORDER BY a.account_id")
                .params(tenantId, partyId).query(JdbcLedgerStore::account).list();
    }

    @Override
    public Optional<Account> account(String tenantId, String accountId) {
        return jdbc.sql(ACCOUNT_SELECT + " WHERE a.tenant_id = ? AND a.account_id = ?")
                .params(tenantId, accountId).query(JdbcLedgerStore::account).optional();
    }

    @Override
    public void insertHold(Hold h) {
        jdbc.sql("INSERT INTO led_hold (tenant_id, hold_id, payment_id, account_id, amount_minor, currency, status, hold_type, "
                        + "core_hold_id, created_at, hold_key, expires_at, freeze_reason, reviewed_by, reviewed_at) "
                        + "VALUES (?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?)")
                .params(h.tenantId(), h.holdId(), h.paymentId(), h.accountId(), h.amount().minorUnits(),
                        h.amount().currency().getCurrencyCode(), h.status().name(), h.holdType().name(),
                        h.coreHoldId(), Timestamp.from(h.createdAt()), h.holdKey(),
                        h.expiresAt() == null ? null : Timestamp.from(h.expiresAt()),
                        h.freezeReason(), h.reviewedBy(),
                        h.reviewedAt() == null ? null : Timestamp.from(h.reviewedAt()))
                .update();
    }

    @Override
    public Optional<Hold> hold(String tenantId, String holdId) {
        return jdbc.sql("SELECT * FROM led_hold WHERE tenant_id = ? AND hold_id = ?").params(tenantId, holdId)
                .query(JdbcLedgerStore::mapHold).optional();
    }

    @Override
    public Optional<Hold> holdByKey(String tenantId, String holdKey) {
        return jdbc.sql("SELECT * FROM led_hold WHERE tenant_id = ? AND hold_key = ? ORDER BY created_at DESC LIMIT 1")
                .params(tenantId, holdKey).query(JdbcLedgerStore::mapHold).optional();
    }

    @Override
    public List<Hold> expiredPlacedHolds(String tenantId, Instant now) {
        return jdbc.sql("SELECT * FROM led_hold WHERE tenant_id = ? AND status = 'PLACED' AND hold_type = 'PAYMENT' "
                        + "AND expires_at IS NOT NULL AND expires_at <= ? ORDER BY expires_at")
                .params(tenantId, Timestamp.from(now)).query(JdbcLedgerStore::mapHold).list();
    }

    @Override
    public void updateHoldStatus(Hold h) {
        jdbc.sql("UPDATE led_hold SET status = ?, updated_at = now() WHERE tenant_id = ? AND hold_id = ?")
                .params(h.status().name(), h.tenantId(), h.holdId()).update();
    }

    @Override
    public void markHoldReviewedReleased(Hold h) {
        jdbc.sql("UPDATE led_hold SET status = ?, reviewed_by = ?, reviewed_at = ?, updated_at = now() "
                        + "WHERE tenant_id = ? AND hold_id = ?")
                .params(h.status().name(), h.reviewedBy(), Timestamp.from(h.reviewedAt()), h.tenantId(), h.holdId())
                .update();
    }

    @Override
    public void extendHold(Hold h) {
        jdbc.sql("UPDATE led_hold SET expires_at = ?, updated_at = now() WHERE tenant_id = ? AND hold_id = ?")
                .params(Timestamp.from(h.expiresAt()), h.tenantId(), h.holdId()).update();
    }

    @Override
    public void insertHoldAudit(HoldAuditEntry e) {
        jdbc.sql("INSERT INTO led_hold_audit (tenant_id, audit_id, hold_id, hold_type, action, actor, reason, occurred_at) "
                        + "VALUES (?, ?, ?, ?, ?, ?, ?, ?)")
                .params(e.tenantId(), e.auditId(), e.holdId(), e.holdType().name(), e.action(), e.actor(),
                        e.reason(), Timestamp.from(e.occurredAt()))
                .update();
    }

    @Override
    public List<HoldAuditEntry> holdAudits(String tenantId, String holdId) {
        return jdbc.sql("SELECT * FROM led_hold_audit WHERE tenant_id = ? AND hold_id = ? "
                        + "ORDER BY occurred_at ASC, audit_id ASC")
                .params(tenantId, holdId).query(JdbcLedgerStore::mapHoldAudit).list();
    }

    private static Hold mapHold(ResultSet rs, int n) throws SQLException {
        Timestamp exp = rs.getTimestamp("expires_at");
        Timestamp rev = rs.getTimestamp("reviewed_at");
        String rawType = rs.getString("hold_type");
        HoldType holdType = rawType == null ? HoldType.PAYMENT : HoldType.valueOf(rawType);
        return new Hold(rs.getString("tenant_id"), rs.getString("hold_id"), rs.getString("payment_id"),
                rs.getString("account_id"), Money.ofMinor(rs.getString("currency"), rs.getLong("amount_minor")),
                HoldState.valueOf(rs.getString("status")), holdType, rs.getString("core_hold_id"),
                rs.getTimestamp("created_at").toInstant(), rs.getString("hold_key"),
                exp == null ? null : exp.toInstant(), rs.getString("freeze_reason"),
                rs.getString("reviewed_by"), rev == null ? null : rev.toInstant());
    }

    private static HoldAuditEntry mapHoldAudit(ResultSet rs, int n) throws SQLException {
        return new HoldAuditEntry(
                rs.getString("tenant_id"),
                rs.getString("audit_id"),
                rs.getString("hold_id"),
                HoldType.valueOf(rs.getString("hold_type")),
                rs.getString("action"),
                rs.getString("actor"),
                rs.getString("reason"),
                rs.getTimestamp("occurred_at").toInstant());
    }

    @Override
    public void insertJournal(Journal j) {
        jdbc.sql("INSERT INTO led_journal (tenant_id, journal_id, payment_id, hold_id, posting_scheme, status, core_sync) "
                        + "VALUES (?, ?, ?, ?, ?, 'PENDING', 'PENDING')")
                .params(j.tenantId(), j.journalId(), j.paymentId(), j.holdId(), j.postingScheme()).update();
        int no = 1;
        for (JournalLine l : j.lines()) {
            jdbc.sql("INSERT INTO led_journal_line (tenant_id, journal_id, line_no, account_id, direction, amount_minor, currency, gl_code) "
                            + "VALUES (?, ?, ?, ?, ?, ?, ?, ?)")
                    .params(j.tenantId(), j.journalId(), no++, l.accountId(), l.direction().name(), l.amount().minorUnits(),
                            l.amount().currency().getCurrencyCode(), l.glCode()).update();
        }
    }

    @Override
    public Optional<Journal> journal(String tenantId, String journalId) {
        return jdbc.sql("SELECT * FROM led_journal WHERE tenant_id = ? AND journal_id = ?").params(tenantId, journalId)
                .query((rs, n) -> journal(rs)).optional();
    }

    @Override
    public Optional<Journal> journalOfHold(String tenantId, String holdId) {
        return jdbc.sql("SELECT * FROM led_journal WHERE tenant_id = ? AND hold_id = ?").params(tenantId, holdId)
                .query((rs, n) -> journal(rs)).optional();
    }

    @Override
    public void markJournalPosted(Journal j) {
        jdbc.sql("UPDATE led_journal SET status = 'POSTED', core_sync = 'SYNCED', core_reference = ?, posted_at = ? WHERE tenant_id = ? AND journal_id = ?")
                .params(j.coreReference(), Timestamp.from(j.postedAt()), j.tenantId(), j.journalId()).update();
    }

    @Override
    public Optional<TenantPolicy> tenantPolicy(String tenantId) {
        return jdbc.sql("SELECT * FROM led_tenant_policy WHERE tenant_id = ?").params(tenantId)
                .query((rs, n) -> {
                    Time start = rs.getTime("cob_start");
                    Time end = rs.getTime("cob_end");
                    return new TenantPolicy(rs.getString("tenant_id"), rs.getString("time_zone"),
                            rs.getBoolean("cob_open"), start == null ? null : start.toLocalTime(),
                            end == null ? null : end.toLocalTime(), rs.getString("cob_policy"));
                }).optional();
    }

    @Override
    public void upsertTenantPolicy(TenantPolicy p) {
        jdbc.sql("INSERT INTO led_tenant_policy (tenant_id, time_zone, cob_open, cob_start, cob_end, cob_policy) "
                        + "VALUES (?, ?, ?, ?, ?, ?) "
                        + "ON CONFLICT (tenant_id) DO UPDATE SET time_zone = EXCLUDED.time_zone, "
                        + "cob_open = EXCLUDED.cob_open, cob_start = EXCLUDED.cob_start, "
                        + "cob_end = EXCLUDED.cob_end, cob_policy = EXCLUDED.cob_policy")
                .params(p.tenantId(), p.timeZone(), p.cobOpen(),
                        p.cobStart() == null ? null : Time.valueOf(p.cobStart()),
                        p.cobEnd() == null ? null : Time.valueOf(p.cobEnd()),
                        p.cobPolicy())
                .update();
    }

    @Override
    public List<PostingScheme> postingSchemes(String tenantId) {
        return jdbc.sql("SELECT * FROM led_posting_scheme WHERE tenant_id = ? ORDER BY scheme")
                .params(tenantId).query(JdbcLedgerStore::mapPostingScheme).list();
    }

    @Override
    public Optional<PostingScheme> postingScheme(String tenantId, String scheme) {
        return jdbc.sql("SELECT * FROM led_posting_scheme WHERE tenant_id = ? AND scheme = ?")
                .params(tenantId, scheme).query(JdbcLedgerStore::mapPostingScheme).optional();
    }

    @Override
    public void upsertPostingScheme(PostingScheme s) {
        jdbc.sql("INSERT INTO led_posting_scheme (tenant_id, scheme, debit_gl_code, credit_gl_code, debit_core_account_id, credit_core_account_id) "
                        + "VALUES (?, ?, ?, ?, ?, ?) "
                        + "ON CONFLICT (tenant_id, scheme) DO UPDATE SET "
                        + "debit_gl_code = EXCLUDED.debit_gl_code, "
                        + "credit_gl_code = EXCLUDED.credit_gl_code, "
                        + "debit_core_account_id = EXCLUDED.debit_core_account_id, "
                        + "credit_core_account_id = EXCLUDED.credit_core_account_id")
                .params(s.tenantId(), s.scheme(), s.debitGlCode(), s.creditGlCode(),
                        s.debitCoreAccountId(), s.creditCoreAccountId())
                .update();
    }

    private static PostingScheme mapPostingScheme(ResultSet rs, int n) throws SQLException {
        return new PostingScheme(rs.getString("tenant_id"), rs.getString("scheme"),
                rs.getString("debit_gl_code"), rs.getString("credit_gl_code"),
                rs.getString("debit_core_account_id"), rs.getString("credit_core_account_id"));
    }

    private Journal journal(ResultSet rs) throws SQLException {
        String tenant = rs.getString("tenant_id");
        String id = rs.getString("journal_id");
        List<JournalLine> lines = jdbc.sql("SELECT * FROM led_journal_line WHERE tenant_id = ? AND journal_id = ? ORDER BY line_no")
                .params(tenant, id).query((l, n) -> new JournalLine(l.getString("account_id"), Direction.valueOf(l.getString("direction")),
                        Money.ofMinor(l.getString("currency"), l.getLong("amount_minor")), l.getString("gl_code"))).list();
        Timestamp posted = rs.getTimestamp("posted_at");
        Instant at = posted == null ? null : posted.toInstant();
        return new Journal(tenant, id, rs.getString("payment_id"), rs.getString("hold_id"),
                rs.getString("posting_scheme"), Journal.Status.valueOf(rs.getString("status")),
                rs.getString("core_reference"), lines, at);
    }

    private static Account account(ResultSet rs, int n) throws SQLException {
        String rawRestrictions = rs.getString("restrictions");
        List<String> restrictions = (rawRestrictions == null || rawRestrictions.isBlank())
                ? List.of()
                : java.util.Arrays.stream(rawRestrictions.split(","))
                        .map(String::trim)
                        .filter(s -> !s.isEmpty())
                        .toList();
        long dailyMinor = rs.getLong("daily_limit_minor");
        long perTxMinor = rs.getLong("per_tx_limit_minor");
        String limitCurr = rs.getString("limit_currency");
        Money dailyLimit = limitCurr == null ? null : Money.ofMinor(limitCurr.trim(), dailyMinor);
        Money perTxLimit = limitCurr == null ? null : Money.ofMinor(limitCurr.trim(), perTxMinor);
        return new Account(rs.getString("tenant_id"), rs.getString("account_id"), rs.getString("party_id"),
                rs.getString("core_account_id"), rs.getString("name"), rs.getString("masked_number"),
                rs.getString("currency").trim(), rs.getString("status"), rs.getString("product_code"),
                restrictions, dailyLimit, perTxLimit);
    }
}
