package com.horus.bap.paymentprocess;

import static org.assertj.core.api.Assertions.assertThat;

import com.horus.bap.paymentprocess.adapter.out.persistence.JdbcStepUpRequirements;
import com.horus.bap.paymentprocess.application.port.out.StepUpRequirements;
import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import org.flywaydb.core.Flyway;
import org.junit.jupiter.api.Test;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.jdbc.datasource.DriverManagerDataSource;
import org.testcontainers.postgresql.PostgreSQLContainer;

/** V21 (#716) on a database that already holds payments: their rows stay as they are, and none of them is listed as waiting. */
class StepUpWaitMigrationTest {

    private static Flyway flyway(DriverManagerDataSource db, String target) {
        return Flyway.configure().dataSource(db).schemas("payment_process").defaultSchema("payment_process")
                .locations("classpath:db/migration").target(target).load();
    }

    @Test
    void rowsWrittenBeforeStayAndAreNotListed() {
        try (PostgreSQLContainer postgres = new PostgreSQLContainer("postgres:17-alpine")) {
            postgres.start();
            var db = new DriverManagerDataSource(postgres.getJdbcUrl() + "&currentSchema=payment_process", postgres.getUsername(), postgres.getPassword());
            flyway(db, "20").migrate();
            JdbcClient jdbc = JdbcClient.create(db);
            jdbc.sql("INSERT INTO prc_step_up_requirement (tenant_id, payment_id, auth_kind, reason_code, created_at) "
                    + "VALUES ('bank-a', 'pmt_1', 'STEP_UP', 'CONFIRMATION_REQUIRED', now())").update();

            flyway(db, "21").migrate();

            var waits = new JdbcStepUpRequirements(jdbc, Clock.systemUTC(), Duration.ofDays(7));
            assertThat(waits.find("bank-a", "pmt_1")).isPresent();
            assertThat(waits.confirmBy("bank-a", "pmt_1")).isEmpty();
            Instant now = Instant.now();
            assertThat(waits.findToConfirm("bank-a", "C-1001", now, now.minus(Duration.ofDays(1)), 10)).isEmpty();
            waits.close("bank-a", "pmt_1", StepUpRequirements.End.CONFIRMED);
            assertThat(waits.find("bank-a", "pmt_1")).isPresent();
        }
    }
}
