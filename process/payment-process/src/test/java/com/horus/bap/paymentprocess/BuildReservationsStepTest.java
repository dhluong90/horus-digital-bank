package com.horus.bap.paymentprocess;

import static org.assertj.core.api.Assertions.assertThat;

import com.horus.bap.paymentprocess.adapter.in.process.PaymentProcessSteps;
import io.github.dhluong90.bpm.process.api.ProcessEngine;
import io.github.dhluong90.bpm.process.api.ProcessInstance;
import io.github.dhluong90.bpm.process.api.StartRequest;
import io.github.dhluong90.bpm.process.spi.HandlerResult;
import io.github.dhluong90.bpm.process.spi.ServiceCall;
import io.github.dhluong90.bpm.process.spi.ServiceTaskHandler;
import java.time.Duration;
import java.util.List;
import java.util.Map;
import java.util.concurrent.CopyOnWriteArrayList;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.test.context.TestConfiguration;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Primary;
import org.springframework.security.core.authority.SimpleGrantedAuthority;
import org.springframework.security.core.context.SecurityContextHolder;
import org.springframework.security.oauth2.jwt.Jwt;
import org.springframework.security.oauth2.jwt.JwtDecoder;
import org.springframework.security.oauth2.server.resource.authentication.JwtAuthenticationToken;
import org.springframework.test.context.ActiveProfiles;
import org.springframework.test.context.DynamicPropertyRegistry;
import org.springframework.test.context.DynamicPropertySource;
import org.testcontainers.postgresql.PostgreSQLContainer;

/** Verifies local build-reservations step constructs a Map object passed via ${instance.reservations} with zero network calls (W97). */
@SpringBootTest(properties = {
        "payment-process.downstream.payments-url=http://unused",
        "payment-process.downstream.ledger-url=http://unused",
        "horus.bpm.processes.jobs.poll-interval=50ms",
        "horus.bpm.processes.definitions.locations[0]=classpath:bpmn-test/test-build-reservations.bpmn",
        "horus.bpm.processes.definitions.locations[1]=classpath:spike/spike-release-map.bpmn",
        "horus.bpm.processes.security.role-permissions.ROLE_TEST=processes:start,processes:read"
})
@ActiveProfiles("dev")
class BuildReservationsStepTest {

    static final PostgreSQLContainer POSTGRES = new PostgreSQLContainer("postgres:17-alpine");

    static {
        POSTGRES.start();
    }

    @DynamicPropertySource
    static void props(DynamicPropertyRegistry r) {
        r.add("spring.datasource.url", () -> POSTGRES.getJdbcUrl() + "&currentSchema=payment_process");
        r.add("spring.datasource.username", POSTGRES::getUsername);
        r.add("spring.datasource.password", POSTGRES::getPassword);
    }

    @TestConfiguration
    static class TestBeans {
        @Bean
        JwtDecoder jwtDecoder() {
            return token -> {
                throw new IllegalStateException("unused");
            };
        }

        @Bean
        @Primary
        FakeDownstreams fakeDownstreams() {
            return new FakeDownstreams();
        }

        @Bean
        List<Map<String, Object>> capturedChildInputs() {
            return new CopyOnWriteArrayList<>();
        }

        @Bean
        ServiceTaskHandler captureMapProbe(List<Map<String, Object>> capturedChildInputs) {
            return new ServiceTaskHandler() {
                @Override
                public String name() {
                    return "spike.captureMap";
                }

                @Override
                public HandlerResult handle(ServiceCall call) {
                    capturedChildInputs.add(call.inputs());
                    return HandlerResult.completed(Map.of("seen", true));
                }
            };
        }
    }

    @Autowired ProcessEngine engine;
    @Autowired List<Map<String, Object>> capturedChildInputs;

    @BeforeEach
    void setUp() {
        capturedChildInputs.clear();
        Jwt jwt = Jwt.withTokenValue("t").header("alg", "none").claim("tenant_id", "bank-a").claim("sub", "test").build();
        SecurityContextHolder.getContext().setAuthentication(
                new JwtAuthenticationToken(jwt, List.of(new SimpleGrantedAuthority("ROLE_TEST"))));
    }

    @AfterEach
    void tearDown() {
        SecurityContextHolder.clearContext();
    }

    @Test
    void extractsReservationIdsFromStageResultsDirectlyWithoutNetwork() {
        ServiceTaskHandler handler = PaymentProcessSteps.buildReservations();
        HandlerResult res = handler.handle(new ServiceCall("bank-a", "inst-1", "build-reservations", "pmt-1", "att-1", Map.of(
                "limit", Map.of("outcome", "WITHIN_LIMIT", "facts", Map.of("limitReservationId", "lres_1")),
                "reserve", Map.of("outcome", "HELD", "facts", Map.of("holdId", "hld_1")),
                "screen", Map.of())));
        assertThat(res).isInstanceOfSatisfying(HandlerResult.Completed.class, completed ->
                assertThat(completed.output()).containsExactlyInAnyOrderEntriesOf(Map.of(
                        "limitReservationId", "lres_1",
                        "holdId", "hld_1")));
    }

    @Test
    @SuppressWarnings("unchecked")
    void passesBuiltReservationsMapIntoCompensationCallActivity() throws Exception {
        ProcessInstance started = engine.start(new StartRequest("test-build-reservations", "pmt-w97", Map.of(
                "limit", Map.of("outcome", "WITHIN_LIMIT", "facts", Map.of("limitReservationId", "LR-101")),
                "reserve", Map.of("outcome", "HELD", "facts", Map.of("holdId", "H-202")),
                "screen", Map.of()), "w97-start-1"));

        long deadline = System.nanoTime() + Duration.ofSeconds(15).toNanos();
        ProcessInstance current = engine.instance(started.id());
        while (System.nanoTime() < deadline && "RUNNING".equals(current.status())) {
            Thread.sleep(25);
            current = engine.instance(started.id());
        }
        assertThat(current.status()).isEqualTo("COMPLETED");
        assertThat(capturedChildInputs).hasSize(1);
        Object raw = capturedChildInputs.get(0).get("reservations");
        assertThat(raw).isInstanceOf(Map.class);
        assertThat((Map<String, Object>) raw).containsEntry("limitReservationId", "LR-101")
                .containsEntry("holdId", "H-202");
    }
}
