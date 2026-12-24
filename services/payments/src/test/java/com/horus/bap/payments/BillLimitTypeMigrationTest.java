package com.horus.bap.payments;

import static org.assertj.core.api.Assertions.assertThat;

import java.sql.Connection;
import java.sql.DriverManager;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.sql.Statement;
import java.util.ArrayList;
import java.util.List;
import org.flywaydb.core.Flyway;
import org.junit.jupiter.api.Test;
import org.testcontainers.postgresql.PostgreSQLContainer;

/**
 * #641, V52 on a day in progress: Satish has paid bills of S$20 (settled) and S$30 (still open), had one of S$40 released, and moved
 * S$100 between his own accounts. All of it was counted together as own transfers.
 */
class BillLimitTypeMigrationTest {

    private static Flyway flyway(PostgreSQLContainer db, String target) {
        return Flyway.configure().dataSource(db.getJdbcUrl(), db.getUsername(), db.getPassword()).schemas("payments")
                .locations("classpath:db/migration").target(target).load();
    }

    private static List<String> rows(Statement st, String sql) throws SQLException {
        List<String> out = new ArrayList<>();
        try (ResultSet rs = st.executeQuery(sql)) {
            while (rs.next()) {
                out.add(rs.getString(1));
            }
        }
        return out;
    }

    private static String payment(String id, String type, long minor, String status, String day) {
        return """
                INSERT INTO pay_order (tenant_id, payment_id, payment_type, party_id, debtor_account_id, creditor_account_id, amount_minor,
                    currency, uetr, status, business_date, created_at)
                VALUES ('bank-a', '%1$s', '%2$s', 'C-2001', 'acc_1', 'acc_2', %3$d, 'SGD', 'uetr-%1$s', 'COMPLETED', %5$s, now());
                INSERT INTO pay_limit_reservation (tenant_id, reservation_id, reservation_key, payment_id, party_id, limit_type, business_date,
                    amount_minor, currency, limit_minor, status, expires_at, created_at)
                VALUES ('bank-a', 'lim_%1$s', 'rk-%1$s', '%1$s', 'C-2001', 'INTERNAL_TRANSFER', %5$s, %3$d, 'SGD', 300000, '%4$s', now(), now());
                """.formatted(id, type, minor, status, day);
    }

    @Test
    void theDaysBillsMoveToTheBillCounterOnceAndStoredLimitsKeepTheirFigures() throws SQLException {
        try (PostgreSQLContainer db = new PostgreSQLContainer("postgres:17-alpine")) {
            db.start();
            flyway(db, "51").migrate();
            try (Connection c = DriverManager.getConnection(db.getJdbcUrl(), db.getUsername(), db.getPassword()); Statement st = c.createStatement()) {
                st.execute("SET search_path TO payments");
                st.execute(payment("b1", "SG_BILL", 2_000, "CONSUMED", "current_date"));
                st.execute(payment("b2", "SG_BILL", 3_000, "RESERVED", "current_date"));
                st.execute(payment("b3", "SG_BILL", 4_000, "RELEASED", "current_date"));
                st.execute(payment("t1", "SG_INTERNAL_OWN", 10_000, "CONSUMED", "current_date"));
                st.execute(payment("old", "SG_BILL", 7_000, "CONSUMED", "current_date - 30"));
                st.execute("""
                        INSERT INTO pay_limit_counter (tenant_id, party_id, limit_type, business_date, currency, reserved_minor) VALUES
                          ('bank-a', 'C-2001', 'INTERNAL_TRANSFER', current_date, 'SGD', 15000),
                          ('bank-a', 'C-2001', 'BILL_PAYMENT', current_date, 'SGD', 100),
                          ('bank-a', 'C-2001', 'INTERNAL_TRANSFER', current_date - 30, 'SGD', 7000);
                        INSERT INTO pay_bank_limit_cap (tenant_id, limit_type, channel, currency, daily_minor, per_payment_minor, change_id,
                            approved_by, approved_at) VALUES
                          ('bank-a', 'SG_BILL', 'ALL', 'SGD', 500000, 1000, 'bcc_1', 'op-checker', now()),
                          ('bank-a', 'SG_BILL', 'WEB', 'SGD', 500000, 700, 'bcc_2', 'op-checker', now()),
                          ('bank-a', 'BILL_PAYMENT', 'WEB', 'SGD', 500000, 900, 'bcc_3', 'op-checker', now()),
                          ('bank-b', 'SG_BILL', 'ALL', 'SGD', 400000, 2000, 'bcc_4', 'op-checker', now());
                        INSERT INTO pay_customer_limit (tenant_id, party_id, limit_type, currency, daily_minor, updated_at)
                        VALUES ('bank-a', 'C-2001', 'SG_BILL', 'SGD', 1000, now())""");

                flyway(db, "52").migrate();

                assertThat(rows(st, "SELECT limit_type || ':' || reserved_minor FROM pay_limit_counter WHERE business_date = current_date ORDER BY 1"))
                        .containsExactly("BILL_PAYMENT:5100", "INTERNAL_TRANSFER:10000");
                assertThat(rows(st, "SELECT reservation_id || ':' || limit_type || ':' || status FROM pay_limit_reservation ORDER BY 1"))
                        .containsExactly("lim_b1:BILL_PAYMENT:CONSUMED", "lim_b2:BILL_PAYMENT:RESERVED", "lim_b3:BILL_PAYMENT:RELEASED",
                                "lim_old:INTERNAL_TRANSFER:CONSUMED", "lim_t1:INTERNAL_TRANSFER:CONSUMED");
                assertThat(rows(st, "SELECT tenant_id || '/' || limit_type || '/' || channel || ':' || per_payment_minor || ':' || change_id "
                        + "FROM pay_bank_limit_cap ORDER BY 1"))
                        .containsExactly("bank-a/BILL_PAYMENT/ALL:1000:bcc_1", "bank-a/BILL_PAYMENT/WEB:900:bcc_3", "bank-a/SG_BILL/WEB:700:bcc_2",
                                "bank-b/BILL_PAYMENT/ALL:2000:bcc_4");
                assertThat(rows(st, "SELECT limit_type || ':' || daily_minor FROM pay_customer_limit")).containsExactly("BILL_PAYMENT:1000");
            }
        }
    }

    /** The other two names of a limit take the same way: a proposal or a limit left behind would hide the limit in force from the checker. */
    @Test
    void waitingProposalsAndLimitsOfEveryOtherNameTakeTheLimitsOwnName() throws SQLException {
        try (PostgreSQLContainer db = new PostgreSQLContainer("postgres:17-alpine")) {
            db.start();
            flyway(db, "51").migrate();
            try (Connection c = DriverManager.getConnection(db.getJdbcUrl(), db.getUsername(), db.getPassword()); Statement st = c.createStatement()) {
                st.execute("SET search_path TO payments");
                for (String[] pair : new String[][] {{"SG_BILL", "BILL_PAYMENT"}, {"SG_FAST_ACCOUNT", "SG_FAST"}, {"SG_INTERNAL_OWN", "INTERNAL_TRANSFER"}}) {
                    st.execute("""
                            INSERT INTO pay_bank_limit_cap (tenant_id, limit_type, channel, currency, daily_minor, per_payment_minor, change_id,
                                approved_by, approved_at) VALUES
                              ('bank-a', '%1$s', 'ALL', 'SGD', 500000, 1000, 'a-%1$s', 'op-checker', now()),
                              ('bank-a', '%1$s', 'WEB', 'SGD', 500000, 700, 'w-%1$s', 'op-checker', now()),
                              ('bank-a', '%2$s', 'WEB', 'SGD', 500000, 900, 'x-%1$s', 'op-checker', now()),
                              ('bank-b', '%2$s', 'ALL', 'SGD', 400000, 2000, 'b-%1$s', 'op-checker', now());
                            INSERT INTO pay_customer_limit (tenant_id, party_id, limit_type, currency, daily_minor, updated_at)
                            VALUES ('bank-a', 'C-2001', '%1$s', 'SGD', 1000, now());
                            INSERT INTO pay_bank_limit_change (tenant_id, change_id, limit_type, channel, currency, daily_minor, per_payment_minor,
                                status, reason, proposed_by, proposed_at, decided_by, decided_at, version) VALUES
                              ('bank-a', 'p-%1$s', '%1$s', 'ALL', 'SGD', 500000, 500000, 'PENDING_APPROVAL', 'r', 'op-maker', now(), NULL, NULL, 1),
                              ('bank-a', 'd-%1$s', '%1$s', 'ALL', 'SGD', 500000, 1000, 'APPROVED', 'r', 'op-maker', now(), 'op-checker', now(), 2)
                            """.formatted(pair[0], pair[1]));
                }

                flyway(db, "52").migrate();

                assertThat(rows(st, "SELECT limit_type || '/' || channel || ':' || per_payment_minor FROM pay_bank_limit_cap WHERE tenant_id = 'bank-a' ORDER BY 1"))
                        .containsExactly("BILL_PAYMENT/ALL:1000", "BILL_PAYMENT/WEB:900", "INTERNAL_TRANSFER/ALL:1000", "INTERNAL_TRANSFER/WEB:900",
                                "SG_BILL/WEB:700", "SG_FAST/ALL:1000", "SG_FAST/WEB:900", "SG_FAST_ACCOUNT/WEB:700", "SG_INTERNAL_OWN/WEB:700");
                assertThat(rows(st, "SELECT limit_type FROM pay_customer_limit ORDER BY 1")).containsExactly("BILL_PAYMENT", "INTERNAL_TRANSFER", "SG_FAST");
                assertThat(rows(st, "SELECT limit_type FROM pay_bank_limit_change WHERE status = 'PENDING_APPROVAL' ORDER BY 1"))
                        .containsExactly("BILL_PAYMENT", "INTERNAL_TRANSFER", "SG_FAST");
                // A decided change is history and keeps the name it was decided under
                assertThat(rows(st, "SELECT limit_type FROM pay_bank_limit_change WHERE status = 'APPROVED' ORDER BY 1"))
                        .containsExactly("SG_BILL", "SG_FAST_ACCOUNT", "SG_INTERNAL_OWN");
            }
        }
    }
}
