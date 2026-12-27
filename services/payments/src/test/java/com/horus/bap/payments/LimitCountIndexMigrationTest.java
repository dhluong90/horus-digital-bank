package com.horus.bap.payments;

import static org.assertj.core.api.Assertions.assertThat;

import java.sql.Connection;
import java.sql.DriverManager;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.sql.Statement;
import java.util.Map;
import java.util.concurrent.TimeUnit;
import org.flywaydb.core.Flyway;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.Timeout;
import org.testcontainers.postgresql.PostgreSQLContainer;

/** #716, V59 on a table with 50,000 reservations: the index is built beside running payments, and the sum of one customer's day uses it. */
class LimitCountIndexMigrationTest {

    private static final String ROWS = """
            INSERT INTO payments.pay_limit_reservation (tenant_id, reservation_id, reservation_key, payment_id, party_id, limit_type, business_date,
                amount_minor, currency, limit_minor, status, expires_at, created_at)
            SELECT 'bank-a', 'lim_' || i, 'rk-' || i, 'pmt_' || i, 'C-' || (i %% 5000), 'SG_FAST', current_date - (i / 5000), 10000, 'SGD', 5000000,
                'CONSUMED', now(), now() FROM generate_series(%d, %d) i""";

    private static Flyway flyway(PostgreSQLContainer db, String target) {
        return Flyway.configure().dataSource(db.getJdbcUrl(), db.getUsername(), db.getPassword()).schemas("payments")
                .locations("classpath:db/migration").configuration(Map.of("flyway.postgresql.transactional.lock", "false")).target(target).load();
    }

    private static String text(Statement st, String sql) throws SQLException {
        StringBuilder out = new StringBuilder();
        try (ResultSet rs = st.executeQuery(sql)) {
            while (rs.next()) {
                out.append(rs.getString(1)).append('\n');
            }
        }
        return out.toString();
    }

    @Test
    @Timeout(value = 3, unit = TimeUnit.MINUTES)
    void theIndexIsBuiltOutsideATransactionAndServesTheSumOfOneDay() throws SQLException {
        try (PostgreSQLContainer db = new PostgreSQLContainer("postgres:17-alpine")) {
            db.start();
            flyway(db, "58").migrate();
            try (Connection c = DriverManager.getConnection(db.getJdbcUrl(), db.getUsername(), db.getPassword()); Statement st = c.createStatement()) {
                st.execute(ROWS.formatted(1, 50_000));
                // What a build that was cut off leaves behind: an index of the same name.
                st.execute("CREATE INDEX pay_limit_reservation_count_idx ON payments.pay_limit_reservation (tenant_id)");

                flyway(db, "59").migrate();

                st.execute("ANALYZE payments.pay_limit_reservation");
                assertThat(text(st, "SELECT indisvalid FROM pg_index WHERE indexrelid = 'payments.pay_limit_reservation_count_idx'::regclass")).isEqualTo("t\n");
                assertThat(text(st, "SELECT indexdef FROM pg_indexes WHERE indexname = 'pay_limit_reservation_count_idx'"))
                        .contains("(tenant_id, party_id, limit_type, business_date)");
                assertThat(text(st, """
                        EXPLAIN SELECT coalesce(sum(amount_minor), 0) FROM payments.pay_limit_reservation
                         WHERE tenant_id = 'bank-a' AND party_id = 'C-17' AND limit_type = 'SG_FAST' AND business_date = current_date AND currency = 'SGD'
                           AND status IN ('RESERVED', 'CONSUMED') AND (created_at, reservation_id) <= (now(), 'lim_17')"""))
                        .contains("pay_limit_reservation_count_idx").doesNotContain("Seq Scan");
            }
        }
    }
}
