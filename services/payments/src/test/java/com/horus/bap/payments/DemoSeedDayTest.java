package com.horus.bap.payments;

import static org.assertj.core.api.Assertions.assertThat;

import java.nio.charset.StandardCharsets;
import java.sql.Connection;
import java.sql.DriverManager;
import java.sql.ResultSet;
import java.sql.Statement;
import java.time.Instant;
import java.time.LocalDate;
import java.time.ZoneId;
import java.time.ZonedDateTime;
import java.util.ArrayList;
import java.util.List;
import org.flywaydb.core.Flyway;
import org.junit.jupiter.api.AfterAll;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;
import org.springframework.core.io.ClassPathResource;
import org.testcontainers.postgresql.PostgreSQLContainer;

/**
 * #703: the demo seed's sample orders belong to the business day they say, whatever the time of day. A match run selects orders by
 * {@code submitted_at} within the business day, so an order dated three hours back fell into yesterday just after midnight and the
 * operations demo found nothing to repair. The test runs the seed with the database clock fixed at the bad times (Singapore time).
 */
class DemoSeedDayTest {

    static final ZoneId SG = ZoneId.of("Asia/Singapore");
    static final PostgreSQLContainer POSTGRES = new PostgreSQLContainer("postgres:17-alpine");
    static int schemas;

    @BeforeAll
    static void start() {
        POSTGRES.start();
    }

    @AfterAll
    static void stop() {
        POSTGRES.stop();
    }

    @ParameterizedTest(name = "at {0} Singapore time")
    @ValueSource(strings = {"2026-12-28T00:00:00", "2026-12-28T00:26:00", "2026-12-28T02:59:00", "2026-12-28T12:00:00", "2026-12-28T23:59:00"})
    void everySampleOrderIsInItsOwnBusinessDay(String singaporeTime) throws Exception {
        ZonedDateTime at = java.time.LocalDateTime.parse(singaporeTime).atZone(SG);
        String schema = "seed" + (++schemas);
        String url = POSTGRES.getJdbcUrl() + (POSTGRES.getJdbcUrl().contains("?") ? "&" : "?") + "currentSchema=" + schema;
        Flyway.configure().dataSource(url, POSTGRES.getUsername(), POSTGRES.getPassword()).schemas(schema).defaultSchema(schema)
                .createSchemas(true).locations("classpath:db/migration").load().migrate();
        String seed = new String(new ClassPathResource("db/seed/R__demo_seed.sql").getInputStream().readAllBytes(), StandardCharsets.UTF_8)
                .replace("now()", "TIMESTAMPTZ '" + at.toInstant() + "'");
        List<String> outside = new ArrayList<>();
        try (Connection c = DriverManager.getConnection(url, POSTGRES.getUsername(), POSTGRES.getPassword()); Statement s = c.createStatement()) {
            s.execute(seed);
            try (ResultSet r = s.executeQuery("SELECT payment_id, business_date, submitted_at, created_at, status_at FROM pay_order ORDER BY payment_id")) {
                while (r.next()) {
                    LocalDate day = r.getDate("business_date").toLocalDate();
                    Instant from = day.atStartOfDay(SG).toInstant();
                    Instant to = day.plusDays(1).atStartOfDay(SG).toInstant();
                    for (String column : List.of("submitted_at", "created_at", "status_at")) {
                        Instant t = r.getTimestamp(column).toInstant();
                        if (t.isAfter(at.toInstant())) {
                            outside.add(r.getString("payment_id") + " " + column + " " + t + " is in the future");
                        }
                        if (t.isBefore(from) || !t.isBefore(to)) {
                            outside.add(r.getString("payment_id") + " " + column + " " + t + " is outside " + day);
                        }
                    }
                }
            }
        }
        assertThat(outside).as("sample orders outside their business day, or later than now, at %s", at).isEmpty();
    }
}
