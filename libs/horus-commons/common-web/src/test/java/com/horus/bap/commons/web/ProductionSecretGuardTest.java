package com.horus.bap.commons.web;

import static org.junit.jupiter.api.Assertions.assertDoesNotThrow;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.HashMap;
import java.util.Map;
import java.util.regex.Matcher;
import java.util.regex.Pattern;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.springframework.core.env.MapPropertySource;
import org.springframework.core.env.StandardEnvironment;

/**
 * #132: the guard runs unless a dev, demo or simulator profile is explicitly active, identifies dev secrets by a fixed
 * list and by marker files, and cannot be switched off from the environment it checks.
 */
class ProductionSecretGuardTest {

    private static StandardEnvironment env(Map<String, Object> props, String... profiles) {
        var env = new StandardEnvironment();
        // The machine's own environment must not decide a unit test.
        env.getPropertySources().remove(StandardEnvironment.SYSTEM_ENVIRONMENT_PROPERTY_SOURCE_NAME);
        env.getPropertySources().remove(StandardEnvironment.SYSTEM_PROPERTIES_PROPERTY_SOURCE_NAME);
        env.setActiveProfiles(profiles);
        env.getPropertySources().addFirst(new MapPropertySource("test", props));
        return env;
    }

    private static String message(StandardEnvironment env) {
        return assertThrows(IllegalStateException.class, () -> ProductionSecretGuard.check(env)).getMessage();
    }

    @Test
    void productionWithTheDemoDatabasePasswordFailsNamingTheSetting() {
        String m = message(env(Map.of("spring.datasource.password", "horus-demo"), "prod"));
        assertTrue(m.contains("spring.datasource.password"), m);
        assertFalse(m.contains("horus-demo"), "the secret itself must not be printed");
    }

    // An 1: the guard cannot be turned off by a setting in the environment it checks.
    @Test
    void theGuardCannotBeSwitchedOffByASetting() {
        var props = new HashMap<String, Object>();
        props.put("spring.datasource.password", "horus-demo");
        props.put("horus.security.production-profiles", "none");
        props.put("HORUS_SECURITY_PRODUCTION_PROFILES", "none");
        props.put("horus.security.demo-secret-markers", "x");
        props.put("HORUS_SECURITY_DEMO_SECRET_MARKERS", "x");
        assertTrue(message(env(props, "prod")).contains("spring.datasource.password"));
    }

    // An 2: fails closed on profile.
    @Test
    void noProfileAndUnknownProfilesAreChecked() {
        for (String[] profiles : new String[][] {{}, {"staging"}, {"uat"}, {"live"}, {"whatever"}, {"prod"}, {"production"}}) {
            assertTrue(message(env(Map.of("spring.datasource.password", "horus-demo"), profiles)).contains("spring.datasource.password"),
                    String.join(",", profiles));
        }
    }

    @Test
    void devDemoAndSimulatorProfilesKeepTheirDemoSecrets() {
        for (String profile : new String[] {"dev", "demo", "simulator"}) {
            var env = env(Map.of("spring.datasource.password", "horus-demo", "horus.demo.password", "ops-demo-1"), profile);
            assertDoesNotThrow(() -> ProductionSecretGuard.check(env), profile);
        }
    }

    // An, should-fix 1: one environment variable (SPRING_PROFILES_ACTIVE=test) must not switch the guard off in a deployment.
    @Test
    void theTestProfileDoesNotSwitchTheGuardOff() {
        assertTrue(message(env(Map.of("spring.datasource.password", "horus-demo"), "test")).contains("spring.datasource.password"));
    }

    @Test
    void aProductionProfileBesideADevProfileIsStillChecked() {
        assertTrue(message(env(Map.of("spring.datasource.password", "horus-demo"), "simulator", "prod")).contains("spring.datasource.password"));
        assertTrue(message(env(Map.of("spring.datasource.password", "horus-demo"), "dev", "live")).contains("spring.datasource.password"));
    }

    @Test
    void realSecretsStartInEveryProfile() {
        var props = Map.<String, Object>of("spring.datasource.password", "x7Qm2-real-vault-value", "horus.services.client-secret", "s3cr3t-from-vault");
        for (String[] profiles : new String[][] {{}, {"prod"}, {"staging"}}) {
            var env = env(props, profiles);
            assertDoesNotThrow(() -> ProductionSecretGuard.check(env));
        }
    }

    // An 4: positive identification and a wider name scan.
    @Test
    void aKnownDevSecretWithoutAnyMarkerWordIsRefused() {
        for (String value : ProductionSecretGuard.KNOWN_DEV_SECRETS) {
            assertTrue(message(env(Map.of("some.client-secret", value))).contains("some.client-secret"), value);
        }
    }

    @Test
    void pepperSaltTokenHmacAndCredentialNamesAreScanned() {
        for (String name : new String[] {"app.pepper", "app.password-salt", "x.api-token", "iam.binding.hmac", "x.credential", "a.rescreen.hash-key",
                "A_B_SECRET", "a.private_key"}) {
            assertTrue(message(env(Map.of(name, "horus-demo"))).contains(name), name);
        }
    }

    @Test
    void aNameThatOnlyContainsKeyAsPartOfAnotherWordIsNotJudgedForLength() {
        assertDoesNotThrow(() -> ProductionSecretGuard.check(env(Map.of("keycloak.base-uri", "http://demo-host", "monkey.name", "demo"))));
    }

    // An, should-fix 2: every value is scanned, whatever the setting is called.
    @Test
    void aKnownDevValueIsRefusedWhateverTheSettingIsCalled() {
        for (String name : new String[] {"app.apikey", "app.privatekey", "APIKEY", "notify.gateway.auth", "x.y"}) {
            assertTrue(message(env(Map.of(name, "horus-services-demo"))).contains(name), name);
        }
        assertTrue(message(env(Map.of("vendor.signing", "abc-CHANGE-ME-xyz"))).contains("vendor.signing"));
    }

    @Test
    void aDevSecretInsideAJdbcUrlOrAJaasStringIsRefused() {
        var props = new HashMap<String, Object>();
        props.put("spring.datasource.url", "jdbc:postgresql://db:5432/payments?user=payments&password=horus-demo");
        props.put("spring.kafka.properties.sasl.jaas.config",
                "org.apache.kafka.common.security.plain.PlainLoginModule required username=\"svc\" password=\"horus-acl-demo\";");
        props.put("app.broker-uri", "amqp://svc:horus-demo@mq:5672");
        String m = message(env(props, "prod"));
        assertTrue(m.contains("spring.datasource.url") && m.contains("spring.kafka.properties.sasl.jaas.config") && m.contains("app.broker-uri"), m);
        assertFalse(m.contains("horus-demo"), "the secret itself must not be printed");
    }

    @Test
    void publicValuesThatShareAWordWithADevSecretStart() {
        var props = new HashMap<String, Object>();
        props.put("spring.datasource.url", "jdbc:postgresql://horus-demo-db.bank.internal:5432/payments?user=payments");
        props.put("spring.datasource.username", "horus");
        props.put("oidc.issuer", "https://login.bank.example/realms/horus-bank");
        props.put("spring.application.name", "payments");
        props.put("app.host", "admin-demo.bank.example");
        props.put("app.label", "horus-demo-1");
        props.put("spring.datasource.password", "x7Qm2-real-vault-value");
        assertDoesNotThrow(() -> ProductionSecretGuard.check(env(props, "prod")));
    }

    @Test
    void aRealValueThatMerelyContainsTheWordDemoIsNotMistakenForADevSecret() {
        assertDoesNotThrow(() -> ProductionSecretGuard.check(env(Map.of("spring.datasource.password", "Xk29!demoQr7vLw0"))));
    }

    // An 3: file-referenced keys.
    @Test
    void aCreditorKeyFileWithTheDevMarkerIsRefused(@TempDir Path dir) throws IOException {
        Path file = dir.resolve("creditor-keys.properties");
        Files.writeString(file, "# DEV-ONLY keys. Generated by tools/gen-dev-creditor-keys.sh.\nactive.bank-a=k1\nkey.bank-a.k1=AAAA\n");
        for (String name : new String[] {"payments.creditor-binding.keys-file", "process.creditor-binding.keys-file"}) {
            String m = message(env(Map.of(name, file.toString())));
            assertTrue(m.contains(name), m);
            assertFalse(m.contains(file.toString()), "the path is not printed");
        }
    }

    @Test
    void aCreditorKeyFileMatchingAKnownDevKeyFingerprintIsRefused(@TempDir Path dir) throws IOException {
        Path file = dir.resolve("keys.properties");
        Files.writeString(file, "active.bank-a=k1\nkey.bank-a.k1=" + "VEVTVC1PTkxZLWJpbmRpbmcta2V5LWJhbmstYS1rMSEh" + "\n");
        assertTrue(message(env(Map.of("payments.creditor-binding.keys-file", file.toString()))).contains("keys-file"));
    }

    @Test
    void aCleanCreditorKeyFileStartsAndAnUnreadableOneFailsClosed(@TempDir Path dir) throws IOException {
        Path file = dir.resolve("keys.properties");
        Files.writeString(file, "active.bank-a=k7\nkey.bank-a.k7=cmVhbC12YXVsdC1rZXktMzItYnl0ZXMtbG9uZy1hdC1sZWFzdA==\n");
        assertDoesNotThrow(() -> ProductionSecretGuard.check(env(Map.of("payments.creditor-binding.keys-file", file.toString()))));
        String missing = dir.resolve("missing.properties").toString();
        assertTrue(message(env(Map.of("payments.creditor-binding.keys-file", missing))).contains("keys-file"));
    }

    @Test
    void anEmptyKeyFileSettingMeansNoFileAndIsAllowed() {
        assertDoesNotThrow(() -> ProductionSecretGuard.check(env(Map.of("payments.creditor-binding.keys-file", ""))));
    }

    // Kiến: empty and obviously weak secrets are refused where the guard runs.
    @Test
    void anEmptyOrShortSecretIsRefusedWhereTheGuardRuns() {
        assertTrue(message(env(Map.of("spring.datasource.password", ""), "prod")).contains("spring.datasource.password"));
        assertTrue(message(env(Map.of("payments.bill-reference.key", "abc123"))).contains("payments.bill-reference.key"));
        assertDoesNotThrow(() -> ProductionSecretGuard.check(env(Map.of("spring.datasource.password", ""), "dev")));
    }

    @Test
    void aNonSecretSettingThatNamesATokenIsNotJudgedForLength() {
        assertDoesNotThrow(() -> ProductionSecretGuard.check(env(Map.of("horus.session.token-ttl", "300", "keycloak.token-uri", "http://k/token"))));
    }

    // Follow-up: the security switch.
    @Test
    void theResourceServerCannotBeSwitchedOffWhereTheGuardRuns() {
        assertTrue(message(env(Map.of("horus.security.enabled", "false"), "prod")).contains("horus.security.enabled"));
        assertTrue(message(env(Map.of("horus.security.enabled", "false"))).contains("horus.security.enabled"));
        assertDoesNotThrow(() -> ProductionSecretGuard.check(env(Map.of("horus.security.enabled", "false"), "dev")));
    }

    // Every secret default the compose stack ships is on the list, so a new demo secret cannot slip past it.
    @Test
    void everyComposeSecretDefaultIsOnTheKnownList() throws IOException {
        // Runs in every build (tools/ci-local.sh, java job): a missing compose file fails instead of skipping the check.
        Path compose = Path.of("../../../deploy/compose.yml");
        assertTrue(Files.exists(compose), "deploy/compose.yml not found from the module directory");
        Matcher m = Pattern.compile("([A-Z0-9_]*(?:PASSWORD|SECRET|KEY)[A-Z0-9_]*):\\s*\\$\\{[A-Z0-9_]+:-([^}]+)\\}").matcher(Files.readString(compose));
        int seen = 0;
        while (m.find()) {
            seen++;
            assertTrue(ProductionSecretGuard.KNOWN_DEV_SECRETS.contains(m.group(2)), m.group(1) + " default is not on the known list");
        }
        assertTrue(seen > 5);
    }
}
