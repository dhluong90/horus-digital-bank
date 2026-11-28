package com.horus.bap.paymentprocess;

import static org.assertj.core.api.Assertions.assertThat;

import com.horus.bap.paymentprocess.application.service.BpmnSubprocessLinter;
import com.horus.bap.paymentprocess.domain.model.SubprocessEnvelope;
import com.horus.bap.paymentprocess.domain.model.SubprocessResult;
import io.github.dhluong90.bpm.process.api.ProcessEngine;
import io.github.dhluong90.bpm.process.spi.HandlerResult;
import io.github.dhluong90.bpm.process.spi.ServiceCall;
import io.github.dhluong90.bpm.process.spi.ServiceTaskHandler;
import java.util.List;
import java.util.Map;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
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

@SpringBootTest(properties = {
        "payment-process.downstream.payments-url=http://unused",
        "payment-process.downstream.ledger-url=http://unused",
        "horus.bpm.processes.jobs.poll-interval=50ms",
        "horus.bpm.processes.definitions.locations[0]=classpath:kit/pay-sample-v1.bpmn",
        "horus.bpm.processes.security.role-permissions.ROLE_KIT=processes:start,processes:read"})
@ActiveProfiles("dev")
class SubprocessContractKitTest {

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
    static class KitSteps {
        @Bean
        JwtDecoder jwtDecoder() {
            return token -> {
                throw new IllegalStateException("not used");
            };
        }

        @Bean
        ServiceTaskHandler sampleStep() {
            return new ServiceTaskHandler() {
                @Override
                public String name() {
                    return "kit.sampleStep";
                }

                @Override
                public HandlerResult handle(ServiceCall call) {
                    boolean enabled = Boolean.TRUE.equals(call.inputs().get("stageEnabled"));
                    if (!enabled) {
                        return HandlerResult.completed(SubprocessResult.skipped().toMap());
                    }
                    return HandlerResult.completed(Map.of(
                            "outcome", "ELIGIBLE",
                            "reasonCode", "",
                            "decisions", List.of(Map.of("ruleSet", "pay-sample", "version", 1, "ruleId", "R-01")),
                            "facts", Map.of("segment", "STANDARD")));
                }
            };
        }
    }

    @Autowired ProcessEngine engine;

    @BeforeEach
    void signIn() {
        Jwt jwt = Jwt.withTokenValue("t").header("alg", "none").claim("tenant_id", "bank-a").claim("sub", "kit").build();
        SecurityContextHolder.getContext().setAuthentication(
                new JwtAuthenticationToken(jwt, List.of(new SimpleGrantedAuthority("ROLE_KIT"))));
    }

    @AfterEach
    void clear() {
        SecurityContextHolder.clearContext();
    }

    @Test
    void conformingSamplePassesLintAndRunsThroughContractKit() throws Exception {
        String xml = new String(getClass().getResourceAsStream("/kit/pay-sample-v1.bpmn").readAllBytes());
        assertThat(new BpmnSubprocessLinter().lintSubprocess(xml)).isEmpty();

        var kit = new SubprocessContractKit(engine);
        var active = kit.run("pay-sample-v1", "kit-1",
                new SubprocessEnvelope("pmt_k1", "uetr-k1", "SG_P2P", "PWA", 1, 1, true), Map.of());
        assertThat(active.outcome()).isEqualTo("ELIGIBLE");
        assertThat(active.decisions()).hasSize(1);
        assertThat(active.facts()).containsEntry("segment", "STANDARD");

        var skipped = kit.run("pay-sample-v1", "kit-2",
                new SubprocessEnvelope("pmt_k2", "uetr-k2", "SG_P2P", "PWA", 1, 1, false), Map.of());
        assertThat(skipped).isEqualTo(SubprocessResult.skipped());
    }
}
