package com.horus.bap.customer.screening;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import java.sql.Connection;
import java.sql.DriverManager;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.sql.Statement;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.Random;
import org.flywaydb.core.Flyway;
import org.junit.jupiter.api.AfterAll;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Test;
import org.springframework.core.io.ClassPathResource;
import org.springframework.jdbc.datasource.init.ScriptUtils;
import org.testcontainers.postgresql.PostgreSQLContainer;

/**
 * The custody of the control audit and the hold ledger the way a bank deploys it: a DBA creates the roles once, Flyway runs as a
 * non-superuser migrator that cannot create roles, and the service connects as a runtime role with DML only (PostgreSQL 17).
 * ADR-0012 decision 11; security review B1, B2.
 */
class AuditCustodyTest {

    static final PostgreSQLContainer POSTGRES = new PostgreSQLContainer("postgres:17-alpine");
    static String base;
    static Connection runtime;

    @BeforeAll
    static void deploy() throws Exception {
        POSTGRES.start();
        base = POSTGRES.getJdbcUrl().replace("/" + POSTGRES.getDatabaseName(), "/custody");
        // the DBA, once: roles and database. The migrator holds no CREATEROLE and is not a superuser.
        try (Connection dba = DriverManager.getConnection(POSTGRES.getJdbcUrl(), POSTGRES.getUsername(), POSTGRES.getPassword());
             Statement st = dba.createStatement()) {
            st.execute("CREATE ROLE customer_audit_owner NOLOGIN");
            st.execute("CREATE ROLE customer_audit_reader NOLOGIN");
            st.execute("CREATE ROLE customer_migrator LOGIN PASSWORD 'm'");
            st.execute("CREATE ROLE customer_app LOGIN PASSWORD 'a'");
            st.execute("GRANT customer_audit_owner TO customer_migrator WITH INHERIT FALSE, SET TRUE");
            st.execute("CREATE DATABASE custody OWNER customer_migrator");
        }
        Flyway.configure().dataSource(base, "customer_migrator", "m").schemas("customer").defaultSchema("customer").createSchemas(true)
                .locations("classpath:db/migration", "classpath:db/seed").placeholders(Map.of("runtime_role", "customer_app")).load().migrate();
        runtime = DriverManager.getConnection(base + "&currentSchema=customer", "customer_app", "a");
        runtime.setAutoCommit(true);
    }

    @AfterAll
    static void close() throws SQLException {
        runtime.close();
    }

    static Connection migrator() throws SQLException {
        return DriverManager.getConnection(base + "&currentSchema=customer", "customer_migrator", "m");
    }

    static void exec(Connection c, String sql) throws SQLException {
        try (Statement st = c.createStatement()) {
            st.execute(sql);
        }
    }

    static String one(Connection c, String sql) throws SQLException {
        try (Statement st = c.createStatement(); ResultSet rs = st.executeQuery(sql)) {
            rs.next();
            return rs.getString(1);
        }
    }

    static void refused(String sql) {
        assertThatThrownBy(() -> exec(runtime, sql)).as(sql).isInstanceOf(SQLException.class)
                .satisfies(e -> assertThat(e.getMessage()).as("refused for a reason, not a typo").doesNotContain("does not exist"));
    }

    @Test
    void v8RanAsAMigratorThatIsNeitherSuperuserNorAbleToCreateRoles() throws Exception {
        assertThat(one(runtime, "SELECT rolsuper::text || rolcreaterole::text FROM pg_roles WHERE rolname = 'customer_migrator'")).isEqualTo("falsefalse");
        assertThat(one(runtime, "SELECT rolsuper::text || rolcreaterole::text FROM pg_roles WHERE rolname = 'customer_app'")).isEqualTo("falsefalse");
        assertThat(one(runtime, "SELECT pg_get_userbyid(relowner) FROM pg_class WHERE oid = 'customer_audit.cus_control_audit'::regclass"))
                .isEqualTo("customer_audit_owner");
        assertThat(one(runtime, "SELECT pg_get_userbyid(nspowner) FROM pg_namespace WHERE nspname = 'customer_audit'")).isEqualTo("customer_audit_owner");
        assertThat(one(runtime, "SELECT string_agg(tgenabled::text, '') FROM pg_trigger WHERE tgrelid = 'customer_audit.cus_control_audit'::regclass AND NOT tgisinternal"))
                .as("both triggers ENABLE ALWAYS").isEqualTo("AA");
    }

    @Test
    void theRuntimeRoleCanAppendAndReadTheAuditAndNothingElse() throws Exception {
        exec(runtime, "INSERT INTO customer_audit.cus_control_audit (tenant_id, audit_id, actor, actor_type, event, subject_type, subject_id, at) "
                + "VALUES ('bank-a', 'cau-it-1', 'system:rescreen', 'SYSTEM', 'CASE_OPENED', 'CASE', 'cas-1', now())");
        String before = one(runtime, "SELECT count(*) FROM customer_audit.cus_control_audit");

        refused("UPDATE customer_audit.cus_control_audit SET actor = 'someone'");
        refused("DELETE FROM customer_audit.cus_control_audit");
        refused("TRUNCATE customer_audit.cus_control_audit");
        refused("DROP TABLE customer_audit.cus_control_audit");
        refused("DROP SCHEMA customer_audit CASCADE");
        refused("DROP SCHEMA customer CASCADE");
        refused("GRANT customer_audit_owner TO customer_app");
        refused("SET ROLE customer_audit_owner");
        refused("SET ROLE customer_migrator");
        refused("ALTER TABLE customer_audit.cus_control_audit DISABLE TRIGGER ALL");
        refused("ALTER TABLE customer_audit.cus_control_audit OWNER TO customer_app");
        refused("CREATE TABLE customer_audit.stolen (x int)");
        refused("CREATE TABLE customer.stolen (x int)");
        refused("CREATE ROLE intruder");
        refused("SET session_replication_role = replica");

        assertThat(one(runtime, "SELECT count(*) FROM customer_audit.cus_control_audit")).isEqualTo(before);
        assertThat(one(runtime, "SELECT string_agg(tgenabled::text, '') FROM pg_trigger WHERE tgrelid = 'customer_audit.cus_control_audit'::regclass AND NOT tgisinternal"))
                .isEqualTo("AA");
        assertThat(one(runtime, "SELECT count(*) FROM pg_auth_members WHERE member = 'customer_app'::regrole")).isEqualTo("0");
    }

    @Test
    void holdsAndProposalsAreAppendOnlyForTheRuntimeRole() throws Exception {
        refused("DELETE FROM cus_party_hold");
        refused("DELETE FROM cus_screening_case");
        refused("DELETE FROM cus_control_change");
        refused("TRUNCATE cus_party_hold");
        refused("DROP TABLE cus_party_hold");
        refused("ALTER TABLE cus_party_hold DISABLE TRIGGER ALL");
        refused("ALTER TABLE cus_party DISABLE TRIGGER cus_party_guard");
        refused("UPDATE cus_party_hold SET kind = 'RESTRICT', party_id = 'C-1001' WHERE hold_id = 'hld-legacy-suspend-C-1004'");
        refused("UPDATE flyway_schema_history SET success = false");
    }

    @Test
    void theSeedDerivesTheFlagsFromTheHoldsAndSurvivesARerun() throws Exception {
        try (Connection m = migrator()) {
            assertThat(one(m, "SELECT restricted || ',' || status FROM cus_party WHERE tenant_id = 'bank-a' AND party_id = 'C-1004'")).isEqualTo("true,SUSPENDED");
            ScriptUtils.executeSqlScript(m, new ClassPathResource("db/seed/R__demo_seed.sql"));
            assertThat(one(m, "SELECT restricted || ',' || status FROM cus_party WHERE tenant_id = 'bank-a' AND party_id = 'C-1004'")).isEqualTo("true,SUSPENDED");
            assertThat(one(m, "SELECT restricted || ',' || status FROM cus_party WHERE tenant_id = 'bank-a' AND party_id = 'C-1001'")).isEqualTo("false,ACTIVE");
        }
    }

    @Test
    void theDeferredCheckFailsTheCommitWhenTheGuardTriggersWereSwitchedOff() throws Exception {
        try (Connection m = migrator()) {
            m.setAutoCommit(false);
            exec(m, "ALTER TABLE cus_party DISABLE TRIGGER cus_party_guard");
            exec(m, "ALTER TABLE cus_party_hold DISABLE TRIGGER cus_party_hold_sync");
            exec(m, "UPDATE cus_party SET restricted = false WHERE tenant_id = 'bank-a' AND party_id = 'C-1004'");
            exec(m, "UPDATE cus_party_hold SET status = status WHERE tenant_id = 'bank-a' AND party_id = 'C-1004'");
            assertThatThrownBy(m::commit).hasMessageContaining("disagree with its active holds");
            m.rollback();
            assertThat(one(m, "SELECT restricted FROM cus_party WHERE tenant_id = 'bank-a' AND party_id = 'C-1004'")).isEqualTo("t");
        }
    }

    @Test
    void theFlagsNeverDriftFromTheHoldsUnderRandomWritesByTheRuntimeRole() throws Exception {
        Random rnd = new Random(309);
        exec(runtime, "INSERT INTO cus_party (tenant_id, party_id, full_name) VALUES ('bank-a', 'R-1', 'Random Party') ON CONFLICT DO NOTHING");
        List<String> active = new ArrayList<>();
        for (int step = 0; step < 400; step++) {
            try {
                switch (rnd.nextInt(4)) {
                    case 0 -> {
                        String id = "hld-r-" + step;
                        String kind = new String[] {"RESTRICT", "SUSPEND", "INTERIM"}[rnd.nextInt(3)];
                        exec(runtime, "INSERT INTO cus_party_hold (tenant_id, hold_id, party_id, kind, source_type, source_id, status, actor_type, placed_by, placed_at) "
                                + "VALUES ('bank-a', '" + id + "', 'R-1', '" + kind + "', 'FRAUD', 's-" + rnd.nextInt(3) + "', 'ACTIVE', 'SYSTEM', 'it', now())");
                        active.add(id);
                    }
                    case 1 -> {
                        if (!active.isEmpty()) {
                            String id = active.remove(rnd.nextInt(active.size()));
                            exec(runtime, "UPDATE cus_party_hold SET status = 'RELEASED', released_by = 'it', released_at = now() WHERE tenant_id = 'bank-a' AND hold_id = '" + id + "'");
                        }
                    }
                    default -> exec(runtime, "UPDATE cus_party SET restricted = " + rnd.nextBoolean() + ", status = '" + (rnd.nextBoolean() ? "SUSPENDED" : "ACTIVE")
                            + "' WHERE tenant_id = 'bank-a' AND party_id = 'R-1'");
                }
            } catch (SQLException refusedOrDuplicate) {
                // refused by a guard, or a duplicate active source: nothing changed
            }
            boolean restricted = Boolean.parseBoolean(one(runtime, "SELECT EXISTS (SELECT 1 FROM cus_party_hold WHERE tenant_id = 'bank-a' AND party_id = 'R-1' "
                    + "AND status = 'ACTIVE' AND kind IN ('RESTRICT', 'INTERIM'))::text"));
            boolean suspended = Boolean.parseBoolean(one(runtime, "SELECT EXISTS (SELECT 1 FROM cus_party_hold WHERE tenant_id = 'bank-a' AND party_id = 'R-1' "
                    + "AND status = 'ACTIVE' AND kind = 'SUSPEND')::text"));
            assertThat(one(runtime, "SELECT restricted || ',' || status FROM cus_party WHERE tenant_id = 'bank-a' AND party_id = 'R-1'"))
                    .as("step %d", step).isEqualTo(restricted + "," + (suspended ? "SUSPENDED" : "ACTIVE"));
        }
    }
}
