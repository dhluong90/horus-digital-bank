package com.horus.bap.payments.adapter.out.persistence;

import com.horus.bap.commons.money.Money;
import com.horus.bap.payments.application.port.out.LimitStore;
import com.horus.bap.payments.domain.model.LimitCounter;
import com.horus.bap.payments.domain.model.LimitReservation;
import com.horus.bap.payments.domain.model.ReservationStatus;
import java.sql.Date;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.sql.Timestamp;
import java.time.Instant;
import java.time.LocalDate;
import java.util.List;
import java.util.Optional;
import org.springframework.jdbc.core.simple.JdbcClient;

public class JdbcLimitStore implements LimitStore {

    private final JdbcClient jdbc;

    public JdbcLimitStore(JdbcClient jdbc) {
        this.jdbc = jdbc;
    }

    @Override
    public void ensureCounter(String tenantId, String partyId, String limitType, LocalDate businessDate, String currency, Instant now) {
        jdbc.sql("""
            INSERT INTO pay_limit_counter (tenant_id, party_id, limit_type, business_date, currency, reserved_minor, updated_at)
            VALUES (?, ?, ?, ?, ?, 0, ?)
            ON CONFLICT (tenant_id, party_id, limit_type, business_date, currency) DO NOTHING
            """)
            .params(tenantId, partyId, limitType, Date.valueOf(businessDate), currency, Timestamp.from(now))
            .update();
    }

    @Override
    public Optional<LimitCounter> findCounter(String tenantId, String partyId, String limitType, LocalDate businessDate, String currency) {
        return jdbc.sql("""
            SELECT * FROM pay_limit_counter
             WHERE tenant_id = ? AND party_id = ? AND limit_type = ? AND business_date = ? AND currency = ?
            """)
            .params(tenantId, partyId, limitType, Date.valueOf(businessDate), currency)
            .query(JdbcLimitStore::mapCounter)
            .optional();
    }

    @Override
    public Optional<LimitCounter> findCounterForUpdate(String tenantId, String partyId, String limitType, LocalDate businessDate, String currency) {
        return jdbc.sql("""
            SELECT * FROM pay_limit_counter
             WHERE tenant_id = ? AND party_id = ? AND limit_type = ? AND business_date = ? AND currency = ?
             FOR UPDATE
            """)
            .params(tenantId, partyId, limitType, Date.valueOf(businessDate), currency)
            .query(JdbcLimitStore::mapCounter)
            .optional();
    }

    @Override
    public void updateCounter(LimitCounter c) {
        jdbc.sql("""
            UPDATE pay_limit_counter
               SET reserved_minor = ?, updated_at = ?
             WHERE tenant_id = ? AND party_id = ? AND limit_type = ? AND business_date = ? AND currency = ?
            """)
            .params(
                c.reserved().minorUnits(),
                Timestamp.from(c.updatedAt()),
                c.tenantId(),
                c.partyId(),
                c.limitType(),
                Date.valueOf(c.businessDate()),
                c.reserved().currency().getCurrencyCode()
            )
            .update();
    }

    @Override
    public Optional<String> findPaymentType(String tenantId, String paymentId) {
        return jdbc.sql("SELECT payment_type FROM pay_order WHERE tenant_id = ? AND payment_id = ?")
            .params(tenantId, paymentId).query(String.class).optional();
    }

    @Override
    public void insertReservation(LimitReservation r) {
        jdbc.sql("""
            INSERT INTO pay_limit_reservation (
                tenant_id, reservation_id, reservation_key, payment_id, party_id, limit_type, business_date,
                amount_minor, currency, limit_minor, status, expires_at, created_at, released_at, pinned_at
            ) VALUES (?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?)
            """)
            .params(
                r.tenantId(),
                r.reservationId(),
                r.reservationKey(),
                r.paymentId(),
                r.partyId(),
                r.limitType(),
                Date.valueOf(r.businessDate()),
                r.amount().minorUnits(),
                r.amount().currency().getCurrencyCode(),
                r.limit().minorUnits(),
                r.status().name(),
                Timestamp.from(r.expiresAt()),
                Timestamp.from(r.createdAt()),
                r.releasedAt() == null ? null : Timestamp.from(r.releasedAt()),
                r.pinnedAt() == null ? null : Timestamp.from(r.pinnedAt())
            )
            .update();
    }

    @Override
    public Optional<LimitReservation> findReservation(String tenantId, String reservationId) {
        return jdbc.sql("""
            SELECT * FROM pay_limit_reservation
             WHERE tenant_id = ? AND reservation_id = ?
            """)
            .params(tenantId, reservationId)
            .query(JdbcLimitStore::mapReservation)
            .optional();
    }

    @Override
    public Optional<LimitReservation> findReservationForUpdate(String tenantId, String reservationId) {
        return jdbc.sql("""
            SELECT * FROM pay_limit_reservation
             WHERE tenant_id = ? AND reservation_id = ?
             FOR UPDATE
            """)
            .params(tenantId, reservationId)
            .query(JdbcLimitStore::mapReservation)
            .optional();
    }

    @Override
    public Optional<LimitReservation> findReservationByKeyForUpdate(String tenantId, String reservationKey) {
        return jdbc.sql("""
            SELECT * FROM pay_limit_reservation
             WHERE tenant_id = ? AND reservation_key = ?
             FOR UPDATE
            """)
            .params(tenantId, reservationKey)
            .query(JdbcLimitStore::mapReservation)
            .optional();
    }

    @Override
    public List<LimitReservation> findExpiredForCounterForUpdate(
        String tenantId, String partyId, String limitType, LocalDate businessDate, String currency, Instant now
    ) {
        return jdbc.sql("""
            SELECT * FROM pay_limit_reservation
             WHERE tenant_id = ? AND party_id = ? AND limit_type = ? AND business_date = ? AND currency = ?
               AND status = 'RESERVED' AND pinned_at IS NULL AND expires_at <= ?
             FOR UPDATE
            """)
            .params(tenantId, partyId, limitType, Date.valueOf(businessDate), currency, Timestamp.from(now))
            .query(JdbcLimitStore::mapReservation)
            .list();
    }

    @Override
    public void updateReservation(LimitReservation r) {
        jdbc.sql("""
            UPDATE pay_limit_reservation
               SET status = ?, released_at = ?, pinned_at = ?
             WHERE tenant_id = ? AND reservation_id = ?
            """)
            .params(
                r.status().name(),
                r.releasedAt() == null ? null : Timestamp.from(r.releasedAt()),
                r.pinnedAt() == null ? null : Timestamp.from(r.pinnedAt()),
                r.tenantId(),
                r.reservationId()
            )
            .update();
    }

    @Override
    public Money countedUpTo(LimitReservation r) {
        String currency = r.amount().currency().getCurrencyCode();
        long minor = jdbc.sql("""
            SELECT coalesce(sum(amount_minor), 0) FROM pay_limit_reservation
             WHERE tenant_id = ? AND party_id = ? AND limit_type = ? AND business_date = ? AND currency = ?
               AND status IN ('RESERVED', 'CONSUMED') AND (created_at, reservation_id) <= (?, ?)
            """)
            .params(r.tenantId(), r.partyId(), r.limitType(), Date.valueOf(r.businessDate()), currency, Timestamp.from(r.createdAt()),
                r.reservationId())
            .query(Long.class)
            .single();
        return Money.ofMinor(currency, minor);
    }

    @Override
    public List<LimitReservation> findDueForSweep(int limit) {
        return jdbc.sql("""
            SELECT * FROM pay_limit_reservation
             WHERE status = 'RESERVED' AND pinned_at IS NULL AND expires_at <= now()
             ORDER BY expires_at
             LIMIT ?
            """)
            .param(limit)
            .query(JdbcLimitStore::mapReservation)
            .list();
    }

    @Override
    public Optional<LimitReservation> findDueForUpdate(String tenantId, String reservationId) {
        return jdbc.sql("""
            SELECT * FROM pay_limit_reservation
             WHERE tenant_id = ? AND reservation_id = ?
               AND status = 'RESERVED' AND pinned_at IS NULL AND expires_at <= now()
             FOR UPDATE
            """)
            .params(tenantId, reservationId)
            .query(JdbcLimitStore::mapReservation)
            .optional();
    }

    private static LimitCounter mapCounter(ResultSet rs, int n) throws SQLException {
        String ccy = rs.getString("currency").trim();
        return new LimitCounter(
            rs.getString("tenant_id"),
            rs.getString("party_id"),
            rs.getString("limit_type"),
            rs.getDate("business_date").toLocalDate(),
            Money.ofMinor(ccy, rs.getLong("reserved_minor")),
            rs.getTimestamp("updated_at").toInstant()
        );
    }

    private static LimitReservation mapReservation(ResultSet rs, int n) throws SQLException {
        String ccy = rs.getString("currency").trim();
        Timestamp released = rs.getTimestamp("released_at");
        Timestamp pinned = rs.getTimestamp("pinned_at");
        return new LimitReservation(
            rs.getString("tenant_id"),
            rs.getString("reservation_id"),
            rs.getString("reservation_key"),
            rs.getString("payment_id"),
            rs.getString("party_id"),
            rs.getString("limit_type"),
            rs.getDate("business_date").toLocalDate(),
            Money.ofMinor(ccy, rs.getLong("amount_minor")),
            Money.ofMinor(ccy, rs.getLong("limit_minor")),
            ReservationStatus.valueOf(rs.getString("status")),
            rs.getTimestamp("expires_at").toInstant(),
            rs.getTimestamp("created_at").toInstant(),
            released == null ? null : released.toInstant(),
            pinned == null ? null : pinned.toInstant()
        );
    }
}
