package com.horus.bap.paymentprocess;

import static org.assertj.core.api.Assertions.assertThat;

import com.horus.bap.paymentprocess.application.service.BpmnSubprocessLinter;
import com.horus.bap.paymentprocess.domain.model.StageDecision;
import com.horus.bap.paymentprocess.domain.model.SubprocessEnvelope;
import com.horus.bap.paymentprocess.domain.model.SubprocessResult;
import com.sun.net.httpserver.HttpServer;
import io.github.dhluong90.bpm.process.api.ProcessEngine;
import java.io.IOException;
import java.io.OutputStream;
import java.net.InetSocketAddress;
import java.nio.charset.StandardCharsets;
import java.util.List;
import java.util.Map;
import java.util.concurrent.atomic.AtomicInteger;
import org.junit.jupiter.api.AfterAll;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.test.context.TestConfiguration;
import org.springframework.context.annotation.Bean;
import org.springframework.core.io.ClassPathResource;
import org.springframework.security.core.authority.SimpleGrantedAuthority;
import org.springframework.security.core.context.SecurityContextHolder;
import org.springframework.security.oauth2.jwt.Jwt;
import org.springframework.security.oauth2.jwt.JwtDecoder;
import org.springframework.security.oauth2.server.resource.authentication.JwtAuthenticationToken;
import org.springframework.test.context.ActiveProfiles;
import org.springframework.test.context.DynamicPropertyRegistry;
import org.springframework.test.context.DynamicPropertySource;
import org.testcontainers.postgresql.PostgreSQLContainer;

/** Contract and integration tests for {@code pay-eligibility-v1} (W09). */
@SpringBootTest(properties = {
        "payment-process.downstream.payments-url=http://unused",
        "payment-process.downstream.ledger-url=http://unused",
        "horus.bpm.processes.jobs.poll-interval=50ms",
        "horus.bpm.processes.security.role-permissions.ROLE_TEST=processes:start,processes:read"
})
@ActiveProfiles("dev")
class PayEligibilitySubprocessTest {

    static final PostgreSQLContainer POSTGRES = new PostgreSQLContainer("postgres:17-alpine");
    static final HttpServer CUSTOMER_SERVER;
    static final AtomicInteger CUSTOMER_CALLS = new AtomicInteger();

    private static final Map<String, String> SEEDED_PARTIES = Map.of(
            "C-1001", partyJson("C-1001", "Satish Kumar", "ACTIVE", "CURRENT", "PRESTIGE", false, "PWA"),
            "C-1002", partyJson("C-1002", "Rohan Nair", "ACTIVE", "CURRENT", "RETAIL", false, "PWA"),
            "C-1003", partyJson("C-1003", "Mei Lin Tan", "ACTIVE", "OVERDUE", "RETAIL", false, "PWA"),
            "C-1004", partyJson("C-1004", "Restricted User", "SUSPENDED", "EXPIRED", "BASIC_ONLY", true, "PWA"),
            "C-RESTR", partyJson("C-RESTR", "Active Restricted", "ACTIVE", "CURRENT", "RETAIL", true, "PWA"),
            "C-MINOR", partyJson("C-MINOR", "Junior Saver", "ACTIVE", "CURRENT", "MINOR", false, "PWA"),
            "C-UNENR", partyJson("C-UNENR", "Branch Only", "ACTIVE", "CURRENT", "RETAIL", false, "UNENROLLED"));

    static {
        POSTGRES.start();
        try {
            CUSTOMER_SERVER = HttpServer.create(new InetSocketAddress(0), 0);
            CUSTOMER_SERVER.createContext("/api/v1/parties/", exchange -> {
                CUSTOMER_CALLS.incrementAndGet();
                String path = exchange.getRequestURI().getPath();
                String prefix = "/api/v1/parties/";
                String suffix = "/payment-facts";
                String partyId = path.substring(prefix.length(), path.length() - suffix.length());
                String json = SEEDED_PARTIES.get(partyId);
                int status = json == null ? 404 : 200;
                if (json == null) {
                    json = "{\"code\":\"PARTY_NOT_FOUND\",\"message\":\"Party not found\"}";
                }
                byte[] body = json.getBytes(StandardCharsets.UTF_8);
                exchange.getResponseHeaders().add("Content-Type", "application/json");
                exchange.sendResponseHeaders(status, body.length);
                try (OutputStream os = exchange.getResponseBody()) {
                    os.write(body);
                }
            });
            CUSTOMER_SERVER.start();
        } catch (IOException e) {
            throw new IllegalStateException(e);
        }
    }

    @AfterAll
    static void stopServer() {
        CUSTOMER_SERVER.stop(0);
    }

    @DynamicPropertySource
    static void props(DynamicPropertyRegistry r) {
        r.add("spring.datasource.url", () -> POSTGRES.getJdbcUrl() + "&currentSchema=payment_process");
        r.add("spring.datasource.username", POSTGRES::getUsername);
        r.add("spring.datasource.password", POSTGRES::getPassword);
        r.add("payment-process.downstream.customer-url",
                () -> "http://localhost:" + CUSTOMER_SERVER.getAddress().getPort());
    }

    @TestConfiguration
    static class TestBeans {
        @Bean
        JwtDecoder jwtDecoder() {
            return token -> {
                throw new IllegalStateException("unused");
            };
        }
    }

    @Autowired ProcessEngine engine;

    @BeforeEach
    void signInAndReset() {
        CUSTOMER_CALLS.set(0);
        Jwt jwt = Jwt.withTokenValue("t").header("alg", "none").claim("tenant_id", "bank-a").claim("sub", "tester").build();
        SecurityContextHolder.getContext().setAuthentication(
                new JwtAuthenticationToken(jwt, List.of(new SimpleGrantedAuthority("ROLE_TEST"))));
    }

    @AfterEach
    void clearAuth() {
        SecurityContextHolder.clearContext();
    }

    @Test
    void bpmnPassesSubprocessLinter() throws Exception {
        String xml = new ClassPathResource("processes/pay-eligibility-v1.bpmn")
                .getContentAsString(StandardCharsets.UTF_8);
        assertThat(new BpmnSubprocessLinter().lintSubprocess(xml)).isEmpty();
    }

    @Test
    void eligibleSeededPartyPassesWithSegmentAndKycFacts() {
        SubprocessResult result = runEligibility("pmt_elig_1", "SG_P2P", "PWA", true, "C-1001");

        assertThat(result.outcome()).isEqualTo("ELIGIBLE");
        assertThat(result.reasonCode()).isNullOrEmpty();
        assertThat(result.facts()).containsEntry("segment", "PRESTIGE").containsEntry("kycState", "CURRENT");
        assertThat(result.decisions()).containsExactly(new StageDecision("pay-eligibility", 1, "E-DEFAULT-ALLOW"));
        assertThat(CUSTOMER_CALLS.get()).isEqualTo(1);
    }

    @Test
    void overdueKycRefusesThirdPartyButAllowsOwnTransfer() {
        SubprocessResult thirdParty = runEligibility("pmt_elig_2", "SG_P2P", "PWA", true, "C-1003");
        assertThat(thirdParty.outcome()).isEqualTo("REFUSED");
        assertThat(thirdParty.reasonCode()).isEqualTo("KYC_REVIEW_REQUIRED");
        assertThat(thirdParty.decisions())
                .containsExactly(new StageDecision("pay-eligibility", 1, "E1-KYC-OVERDUE-THIRD-PARTY"));

        SubprocessResult own = runEligibility("pmt_elig_3", "OWN_TRANSFER", "PWA", true, "C-1003");
        assertThat(own.outcome()).isEqualTo("ELIGIBLE");
        assertThat(own.decisions()).containsExactly(new StageDecision("pay-eligibility", 1, "E-DEFAULT-ALLOW"));
    }

    @Test
    void suspendedRestrictedMinorAndUnenrolledPartiesAreRefusedWithRuleReason() {
        SubprocessResult suspended = runEligibility("pmt_elig_4", "SG_P2P", "PWA", true, "C-1004");
        assertThat(suspended.outcome()).isEqualTo("REFUSED");
        assertThat(suspended.reasonCode()).isEqualTo("CUSTOMER_NOT_ELIGIBLE");
        assertThat(suspended.decisions()).containsExactly(new StageDecision("pay-eligibility", 1, "E1-PARTY-INACTIVE"));

        SubprocessResult restricted = runEligibility("pmt_elig_5", "SG_P2P", "PWA", true, "C-RESTR");
        assertThat(restricted.outcome()).isEqualTo("REFUSED");
        assertThat(restricted.reasonCode()).isEqualTo("ACCOUNT_RESTRICTED");
        assertThat(restricted.decisions()).containsExactly(new StageDecision("pay-eligibility", 1, "E2-PARTY-RESTRICTED"));

        SubprocessResult minor = runEligibility("pmt_elig_6", "SG_FAST", "PWA", true, "C-MINOR");
        assertThat(minor.outcome()).isEqualTo("REFUSED");
        assertThat(minor.reasonCode()).isEqualTo("SEGMENT_NOT_ELIGIBLE");
        assertThat(minor.decisions())
                .containsExactly(new StageDecision("pay-eligibility", 1, "E4-SEGMENT-MINOR-THIRD-PARTY"));

        SubprocessResult unenrolled = runEligibility("pmt_elig_7", "SG_P2P", "PWA", true, "C-UNENR");
        assertThat(unenrolled.outcome()).isEqualTo("REFUSED");
        assertThat(unenrolled.reasonCode()).isEqualTo("CHANNEL_NOT_ENTITLED");
        assertThat(unenrolled.decisions())
                .containsExactly(new StageDecision("pay-eligibility", 1, "E3-CHANNEL-NOT-ENTITLED"));
    }

    @Test
    void unknownPartyReturnsCustomerNotEligibleWithoutUncaughtError() {
        SubprocessResult missing = runEligibility("pmt_elig_8", "SG_P2P", "PWA", true, "C-MISSING");
        assertThat(missing.outcome()).isEqualTo("REFUSED");
        assertThat(missing.reasonCode()).isEqualTo("CUSTOMER_NOT_ELIGIBLE");
        assertThat(missing.decisions()).isEmpty();
        assertThat(missing.facts()).isEmpty();
    }

    @Test
    void disabledStageSkipsWithoutCallingCustomerService() {
        SubprocessResult skipped = runEligibility("pmt_elig_9", "SG_P2P", "PWA", false, "C-1001");
        assertThat(skipped).isEqualTo(SubprocessResult.skipped());
        assertThat(CUSTOMER_CALLS.get()).isZero();
    }

    private SubprocessResult runEligibility(String paymentId, String paymentType, String channel,
                                            boolean stageEnabled, String partyId) {
        var kit = new SubprocessContractKit(engine);
        var env = new SubprocessEnvelope(paymentId, "uetr-" + paymentId, paymentType, channel, 1, 1, stageEnabled);
        try {
            return kit.run("pay-eligibility-v1", paymentId, env, Map.of("partyId", partyId));
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
            throw new IllegalStateException(e);
        }
    }

    private static String partyJson(String partyId, String fullName, String status, String kycState,
                                    String segment, boolean restricted, String channel) {
        return "{\"partyId\":\"" + partyId + "\",\"fullName\":\"" + fullName + "\",\"status\":\"" + status
                + "\",\"kycState\":\"" + kycState + "\",\"segment\":\"" + segment + "\",\"restricted\":" + restricted
                + ",\"channel\":\"" + channel + "\"}";
    }
}
