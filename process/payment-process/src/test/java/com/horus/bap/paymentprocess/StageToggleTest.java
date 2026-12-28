package com.horus.bap.paymentprocess;

import static org.assertj.core.api.Assertions.assertThat;

import com.horus.bap.commons.money.Money;
import com.horus.bap.paymentprocess.adapter.out.process.EngineProcessLauncher;
import com.horus.bap.paymentprocess.adapter.out.process.StageToggleProperties;
import com.horus.bap.paymentprocess.application.port.out.CaseStore;
import com.horus.bap.paymentprocess.domain.model.CaseStatus;
import com.horus.bap.paymentprocess.domain.model.CreditorKind;
import com.horus.bap.paymentprocess.domain.model.PaymentCase;
import com.horus.bap.paymentprocess.domain.model.PaymentTypeCatalog;
import io.github.dhluong90.bpm.process.api.StartRequest;
import com.horus.bap.paymentprocess.domain.model.SubprocessResult;
import io.github.dhluong90.bpm.process.api.ProcessEngine;
import io.github.dhluong90.bpm.process.api.ProcessInstance;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Duration;
import java.time.Instant;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.context.properties.EnableConfigurationProperties;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.test.context.TestConfiguration;
import org.springframework.boot.test.context.runner.ApplicationContextRunner;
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

/**
 * Verifies per-stage toggles in {@code payment-order}, the {@code SKIPPED} subprocess contract, and profile validation
 * (W100 / #137).
 */
@SpringBootTest(properties = {
        "payment-process.downstream.payments-url=http://unused",
       
        "payment-process.downstream.customer-url=http://unused",
        "horus.bpm.processes.jobs.poll-interval=50ms",
        "horus.bpm.processes.security.role-permissions.ROLE_TEST=processes:start,processes:read"
})
@ActiveProfiles("dev")
class StageToggleTest {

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
    static class Fakes {
        @Bean
        @Primary
        FakeDownstreams fakeDownstreams() {
            return new FakeDownstreams();
        }

        @Bean
        JwtDecoder jwtDecoder() {
            return token -> {
                throw new IllegalStateException("tests use SecurityContextHolder");
            };
        }
    }

    @EnableConfigurationProperties(StageToggleProperties.class)
    static class ToggleBindingConfig {
    }

    @Autowired ProcessEngine engine;
    @Autowired CaseStore cases;
    @Autowired FakeDownstreams downstream;
    @Autowired StageToggleProperties defaultStages;

    @BeforeEach
    void setUp() {
        downstream.reset();
        Jwt jwt = Jwt.withTokenValue("t").header("alg", "none").claim("tenant_id", "bank-a").claim("sub", "tester").build();
        SecurityContextHolder.getContext().setAuthentication(
                new JwtAuthenticationToken(jwt, List.of(new SimpleGrantedAuthority("ROLE_TEST"))));
    }

    @AfterEach
    void tearDown() {
        SecurityContextHolder.clearContext();
    }

    @Test
    void disablingEligibilityReturnsSkippedWithZeroPartyCallsAndCompletes() throws Exception {
        ProcessInstance instance = runPayment("pmt_tog_elig", 20_000L, new StageToggleProperties(false, true, true));

        assertThat(SubprocessResult.fromMap(instance.variables().get("eligibility")))
                .isEqualTo(SubprocessResult.skipped());
        // The party reads are the debtor name for the order and the screening exemption, never the eligibility check.
        assertThat(downstream.calls).containsExactly(
                "partyFacts", "createOrder", "accountFacts", "accountRelationship", "accountFacts", "validateOrder", "accountFacts", "accountFacts", "partyFacts", "accountRelationship", "accountRelationship",
                "reserveLimit", "authorise", "submitToHub", "sendAlert");
        assertThat(cases.find("bank-a", "pmt_tog_elig")).get()
                .extracting(PaymentCase::status).isEqualTo(CaseStatus.COMPLETED);
    }

    @Test
    void disablingValidationReturnsSkippedWithZeroValidationCallsAndCompletes() throws Exception {
        ProcessInstance instance = runPayment("pmt_tog_val", 20_000L, new StageToggleProperties(true, false, true));

        assertThat(SubprocessResult.fromMap(instance.variables().get("validation")))
                .isEqualTo(SubprocessResult.skipped());
        // The own-account screening exemption (D-110) reads the accounts and the customer itself, so only the validation reads are absent:
        // the debit and credit facts of the validation stage come before createOrder's order.
        assertThat(downstream.calls.subList(0, downstream.calls.indexOf("validateOrder"))).doesNotContain("accountRelationship", "accountFacts");
        assertThat(downstream.calls).containsExactly(
                "partyFacts", "createOrder", "partyFacts", "validateOrder", "accountFacts", "accountFacts", "partyFacts", "accountRelationship", "accountRelationship",
                "reserveLimit", "authorise", "submitToHub", "sendAlert");
        assertThat(cases.find("bank-a", "pmt_tog_val")).get()
                .extracting(PaymentCase::status).isEqualTo(CaseStatus.COMPLETED);
    }

    @Test
    void disablingNotifyReturnsSkippedWithZeroAlertCallsOnCompletedAndRejected() throws Exception {
        ProcessInstance completed = runPayment("pmt_tog_notify_ok", 20_000L, new StageToggleProperties(true, true, false));
        assertThat(SubprocessResult.fromMap(completed.variables().get("notify")))
                .isEqualTo(SubprocessResult.skipped());
        assertThat(downstream.calls).doesNotContain("sendAlert");
        assertThat(cases.find("bank-a", "pmt_tog_notify_ok")).get()
                .extracting(PaymentCase::status).isEqualTo(CaseStatus.COMPLETED);

        downstream.reset();
        ProcessInstance rejected = runPayment("pmt_tog_notify_rej", 350_000L, new StageToggleProperties(true, true, false));
        assertThat(SubprocessResult.fromMap(rejected.variables().get("notify")))
                .isEqualTo(SubprocessResult.skipped());
        assertThat(downstream.calls).doesNotContain("sendAlert");
        assertThat(cases.find("bank-a", "pmt_tog_notify_rej")).get()
                .extracting(PaymentCase::status).isEqualTo(CaseStatus.REJECTED);
    }

    @Test
    void disablingAllOptionalStagesRunsMandatoryMoneySafetyStagesOnly() throws Exception {
        ProcessInstance instance = runPayment("pmt_tog_all", 20_000L, new StageToggleProperties(false, false, false));

        assertThat(SubprocessResult.fromMap(instance.variables().get("eligibility")))
                .isEqualTo(SubprocessResult.skipped());
        assertThat(SubprocessResult.fromMap(instance.variables().get("validation")))
                .isEqualTo(SubprocessResult.skipped());
        assertThat(SubprocessResult.fromMap(instance.variables().get("notify")))
                .isEqualTo(SubprocessResult.skipped());
        assertThat(downstream.calls).containsExactly(
                "partyFacts", "createOrder", "validateOrder", "accountFacts", "accountFacts", "partyFacts", "accountRelationship", "accountRelationship",
                "reserveLimit", "authorise", "submitToHub");
        assertThat(cases.find("bank-a", "pmt_tog_all")).get()
                .extracting(PaymentCase::status).isEqualTo(CaseStatus.COMPLETED);
    }

    @Test
    void defaultSpringConfigurationEnablesAllStagesAndBindsOverrides() {
        assertThat(defaultStages).isEqualTo(new StageToggleProperties(true, true, true));

        new ApplicationContextRunner()
                .withUserConfiguration(ToggleBindingConfig.class)
                .withPropertyValues(
                        "payment-process.stages.eligibility-enabled=false",
                        "payment-process.stages.validation-enabled=false",
                        "payment-process.stages.notify-enabled=false")
                .run(ctx -> assertThat(ctx.getBean(StageToggleProperties.class))
                        .isEqualTo(new StageToggleProperties(false, false, false)));
    }

    @Test
    void applyProfileScriptAcceptsBankAAndRejectsDisabledMandatoryStages() throws Exception {
        Path root = locateRepoRoot();
        Path script = root.resolve("tools/apply-profile.sh");
        Path bankA = root.resolve("profiles/bank-a/profile.yaml");

        ProcessResult ok = runScript(script, bankA);
        assertThat(ok.exitCode()).as("bank-a check output: %s", ok.output()).isZero();

        Path tmpDir = Files.createTempDirectory("profile-check-test");
        try {
            for (String mandatory : List.of("pay-funds-reservation-v1", "pay-hub-submit-v1")) {
                Path badEnabled = tmpDir.resolve(mandatory + "-disabled.yaml");
                Files.writeString(badEnabled, """
                        profile: bank-a
                        stages:
                          %s: { enabled: false }
                        """.formatted(mandatory));
                ProcessResult badEnabledRes = runScript(script, badEnabled);
                assertThat(badEnabledRes.exitCode()).isNotZero();
                assertThat(badEnabledRes.output()).contains(mandatory);

                Path badList = tmpDir.resolve(mandatory + "-list.yaml");
                Files.writeString(badList, """
                        profile: bank-a
                        paymentTypes:
                          SG_P2P: { family: payment-order, disabledStages: [%s] }
                        """.formatted(mandatory));
                ProcessResult badListRes = runScript(script, badList);
                assertThat(badListRes.exitCode()).isNotZero();
                assertThat(badListRes.output()).contains(mandatory);
            }
        } finally {
            try (var stream = Files.walk(tmpDir)) {
                stream.sorted(java.util.Comparator.reverseOrder()).forEach(p -> {
                    try {
                        Files.deleteIfExists(p);
                    } catch (Exception ignored) {
                    }
                });
            }
        }
    }

    private ProcessInstance runPayment(String paymentId, long amountMinor, StageToggleProperties toggles)
            throws InterruptedException {
        PaymentCase c = PaymentCase.open(
                "bank-a", paymentId, "C-1001", "INTERNAL_TRANSFER",
                FakeDownstreams.EVERYDAY, FakeDownstreams.SAVINGS,
                Money.ofMinor("SGD", amountMinor), "Stage toggle test", null,
                UUID.randomUUID().toString(), Instant.now());
        cases.insert(c);
        String instanceId = new EngineProcessLauncher(engine, toggles, new PaymentTypeCatalog(java.util.Map.of("INTERNAL_TRANSFER",
                new PaymentTypeCatalog.Settings("ON_US_ACCOUNT", CreditorKind.OWN_ACCOUNT)))).start(c, null, false);
        cases.setInstanceId("bank-a", paymentId, instanceId);

        long deadline = System.nanoTime() + Duration.ofSeconds(30).toNanos();
        ProcessInstance current = engine.instance(instanceId);
        while (System.nanoTime() < deadline && "RUNNING".equals(current.status())) {
            Thread.sleep(50);
            current = engine.instance(instanceId);
        }
        assertThat(current.status()).as("payment-order %s status", paymentId).isEqualTo("COMPLETED");
        return current;
    }

    private static Path locateRepoRoot() {
        Path dir = Path.of("").toAbsolutePath();
        while (dir != null && !Files.exists(dir.resolve("tools/apply-profile.sh"))) {
            dir = dir.getParent();
        }
        if (dir == null) {
            throw new IllegalStateException("Could not locate tools/apply-profile.sh from working directory");
        }
        return dir;
    }

    private static ProcessResult runScript(Path script, Path profile) throws Exception {
        Process p = new ProcessBuilder("bash", script.toString(), "--check", profile.toString())
                .redirectErrorStream(true)
                .start();
        String out = new String(p.getInputStream().readAllBytes(), java.nio.charset.StandardCharsets.UTF_8);
        int code = p.waitFor();
        return new ProcessResult(code, out);
    }

    private record ProcessResult(int exitCode, String output) {
    }
}
