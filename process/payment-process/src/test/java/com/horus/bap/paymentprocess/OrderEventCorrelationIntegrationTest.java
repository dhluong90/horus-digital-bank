package com.horus.bap.paymentprocess;

import static org.assertj.core.api.Assertions.assertThat;

import com.horus.bap.paymentprocess.adapter.in.kafka.OrderEventConsumer;
import com.horus.bap.paymentprocess.application.port.out.ProcessMessageCorrelator;
import com.horus.bap.paymentprocess.application.service.OrderEventCorrelator;
import com.horus.bap.paymentprocess.application.service.OrderEventCorrelator.Result;
import io.github.dhluong90.bpm.process.api.ProcessEngine;
import io.github.dhluong90.bpm.process.api.ProcessInstance;
import io.github.dhluong90.bpm.process.api.StartRequest;
import java.time.Duration;
import java.util.List;
import java.util.Map;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.concurrent.TimeUnit;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.test.context.TestConfiguration;
import org.springframework.context.annotation.Bean;
import org.springframework.security.core.authority.SimpleGrantedAuthority;
import org.springframework.security.core.context.SecurityContextHolder;
import org.springframework.security.oauth2.jwt.Jwt;
import org.springframework.security.oauth2.jwt.JwtDecoder;
import org.springframework.security.oauth2.server.resource.authentication.JwtAuthenticationToken;
import org.springframework.test.context.ActiveProfiles;
import org.springframework.test.context.DynamicPropertyRegistry;
import org.springframework.test.context.DynamicPropertySource;
import org.testcontainers.postgresql.PostgreSQLContainer;
import tools.jackson.databind.ObjectMapper;

/**
 * Integration test proving {@link OrderEventCorrelator} + {@link ProcessMessageCorrelator} retries when a
 * {@code payments.order.accepted.v1} event arrives before the catch is armed, and delivers once the instance starts.
 */
@SpringBootTest(properties = {
        "payment-process.downstream.payments-url=http://unused",
        "payment-process.downstream.ledger-url=http://unused",
        "horus.bpm.processes.definitions.locations[0]=classpath:bpmn-test/test-order-event-wait.bpmn",
        "horus.bpm.processes.security.role-permissions.ROLE_TEST_CALLER=processes:start,processes:read"
})
@ActiveProfiles("dev")
class OrderEventCorrelationIntegrationTest {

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
    static class StubJwt {
        @Bean
        JwtDecoder jwtDecoder() {
            return token -> {
                throw new IllegalStateException("not used");
            };
        }
    }

    @Autowired ProcessEngine engine;
    @Autowired ProcessMessageCorrelator messageCorrelator;
    @Autowired ObjectMapper json;

    @AfterEach
    void clearSecurity() {
        SecurityContextHolder.clearContext();
    }

    @Test
    void delayedCatchArmedAfterEventArrivalIsCorrelatedOnRetry() throws Exception {
        String uetr = "7c9e6679-7425-40de-944b-e07fc1f90ae7";
        String payload = """
                {"specversion":"1.0","id":"evt_int_1","source":"/horus/dbk/payments",
                "type":"payments.order.accepted.v1","subject":"pmt_int_1",
                "time":"2026-11-29T10:00:00Z","tenantid":"bank-a","uetr":"%s",
                "data":{"paymentId":"pmt_int_1","uetr":"%s","status":"ACCEPTED"}}
                """.formatted(uetr, uetr);

        OrderEventCorrelator fastCorrelator = new OrderEventCorrelator(
                messageCorrelator,
                json,
                List.of(Duration.ofMillis(150), Duration.ofMillis(300), Duration.ofMillis(600)),
                d -> Thread.sleep(d.toMillis()));
        OrderEventConsumer consumer = new OrderEventConsumer(fastCorrelator);

        var executor = Executors.newSingleThreadExecutor();
        try {
            // Start the process instance 100ms AFTER the consumer begins handling the event, so attempt 1 hits
            // MessageNotCorrelatedException and retry attempt 2 delivers the message.
            Future<String> instanceIdFuture = executor.submit(() -> {
                Thread.sleep(100);
                Jwt jwt = Jwt.withTokenValue("t").header("alg", "none")
                        .claim("tenant_id", "bank-a").claim("sub", "test").build();
                SecurityContextHolder.getContext().setAuthentication(new JwtAuthenticationToken(
                        jwt, List.of(new SimpleGrantedAuthority("ROLE_TEST_CALLER"))));
                try {
                    return engine.start(new StartRequest(
                            "test-order-event-wait", "pmt_int_1", Map.of("uetr", uetr), "start-int-1")).id();
                } finally {
                    SecurityContextHolder.clearContext();
                }
            });

            consumer.onMessage(payload);
            String instanceId = instanceIdFuture.get(5, TimeUnit.SECONDS);

            Jwt jwt = Jwt.withTokenValue("t").header("alg", "none")
                    .claim("tenant_id", "bank-a").claim("sub", "test").build();
            SecurityContextHolder.getContext().setAuthentication(new JwtAuthenticationToken(
                    jwt, List.of(new SimpleGrantedAuthority("ROLE_TEST_CALLER"))));
            ProcessInstance instance = awaitEnded(instanceId);
            assertThat(instance.status()).isEqualTo("COMPLETED");
            assertThat(instance.variables()).containsEntry("orderStatus", "ACCEPTED");
        } finally {
            executor.shutdownNow();
        }
    }

    private ProcessInstance awaitEnded(String id) throws InterruptedException {
        long deadline = System.nanoTime() + Duration.ofSeconds(10).toNanos();
        ProcessInstance instance = engine.instance(id);
        while (System.nanoTime() < deadline && "RUNNING".equals(instance.status())) {
            Thread.sleep(50);
            instance = engine.instance(id);
        }
        return instance;
    }
}
