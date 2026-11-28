package com.horus.bap.paymentprocess;

import static org.assertj.core.api.Assertions.assertThat;

import com.horus.bap.paymentprocess.domain.model.SubprocessResult;
import io.github.dhluong90.bpm.process.api.ProcessEngine;
import io.github.dhluong90.bpm.process.api.ProcessInstance;
import io.github.dhluong90.bpm.process.api.StartRequest;
import io.github.dhluong90.bpm.process.spi.AdapterCall;
import io.github.dhluong90.bpm.process.spi.AdapterResult;
import io.github.dhluong90.bpm.process.spi.ServiceAdapter;
import java.time.Duration;
import java.util.Arrays;
import java.util.List;
import java.util.Map;
import java.util.concurrent.atomic.AtomicInteger;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.beans.factory.annotation.Value;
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

@SpringBootTest(properties = {
        "payment-process.downstream.payments-url=http://unused",
        "payment-process.downstream.ledger-url=http://unused",
        "horus.bpm.processes.definitions.locations[0]=classpath:kit/pay-12-child-step-v1.bpmn",
        "horus.bpm.processes.definitions.locations[1]=classpath:kit/pay-12-child-parent-v1.bpmn",
        "horus.bpm.processes.security.role-permissions.ROLE_KIT=processes:start,processes:read"})
@ActiveProfiles("dev")
class JobPollLatencyGateTest {

    private static final Logger log = LoggerFactory.getLogger(JobPollLatencyGateTest.class);
    private static final long MAX_P99_MS = 2000L;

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
    static class GateHandlers {
        @Bean
        JwtDecoder jwtDecoder() {
            return token -> {
                throw new IllegalStateException("not used");
            };
        }

        @Bean
        ServiceAdapter gateChildStep() {
            return new ServiceAdapter() {
                @Override
                public String name() {
                    return "gate.childStep";
                }

                @Override
                public AdapterResult execute(AdapterCall call) {
                    return AdapterResult.completed(SubprocessResult.ok("OK", List.of(), Map.of()).toMap());
                }
            };
        }
    }

    @Autowired ProcessEngine engine;
    @Value("${horus.bpm.processes.jobs.poll-interval}") Duration pollInterval;

    @BeforeEach
    void signIn() {
        Jwt jwt = Jwt.withTokenValue("t").header("alg", "none").claim("tenant_id", "bank-a").claim("sub", "gate").build();
        SecurityContextHolder.getContext().setAuthentication(
                new JwtAuthenticationToken(jwt, List.of(new SimpleGrantedAuthority("ROLE_KIT"))));
    }

    @AfterEach
    void clear() {
        SecurityContextHolder.clearContext();
    }

    @Test
    void twelveChildPaymentP99LatencyIsUnderTwoSecondsAtFiftyMsPollInterval() throws Exception {
        assertThat(pollInterval).isEqualTo(Duration.ofMillis(50));

        AtomicInteger seq = new AtomicInteger();
        // Warmup run so JIT / statement caches settle before sampling
        runOnce("gate-warm-" + seq.incrementAndGet());

        int samples = 15;
        long[] latenciesMs = new long[samples];
        for (int i = 0; i < samples; i++) {
            latenciesMs[i] = runOnce("gate-run-" + seq.incrementAndGet());
        }
        Arrays.sort(latenciesMs);
        long p50 = percentile(latenciesMs, 50);
        long p95 = percentile(latenciesMs, 95);
        long p99 = percentile(latenciesMs, 99);
        long max = latenciesMs[samples - 1];

        String report = String.format(
                "LATENCY_GATE twelve-child poll-interval=%dms samples=%d p50=%dms p95=%dms p99=%dms max=%dms limit=%dms",
                pollInterval.toMillis(), samples, p50, p95, p99, max, MAX_P99_MS);
        System.out.println(report);
        log.info(report);

        assertThat(p99).as("12-child payment p99 latency (ms)").isLessThan(MAX_P99_MS);
    }

    private long runOnce(String key) throws InterruptedException {
        long startNs = System.nanoTime();
        ProcessInstance started = engine.start(StartRequest.of("pay-12-child-parent-v1")
                .withBusinessKey(key)
                .withIdempotencyKey(key));
        long deadline = startNs + Duration.ofSeconds(10).toNanos();
        ProcessInstance current = engine.instance(started.id());
        while (System.nanoTime() < deadline && "RUNNING".equals(current.status())) {
            Thread.sleep(15);
            current = engine.instance(started.id());
        }
        long elapsedMs = Duration.ofNanos(System.nanoTime() - startNs).toMillis();
        assertThat(current.status()).isEqualTo("COMPLETED");
        return elapsedMs;
    }

    private static long percentile(long[] sorted, int pct) {
        int idx = Math.max(0, (int) Math.ceil((pct / 100.0) * sorted.length) - 1);
        return sorted[Math.min(idx, sorted.length - 1)];
    }
}
