package com.horus.bap.commons.web;

import static org.junit.jupiter.api.Assertions.assertDoesNotThrow;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.util.Map;
import org.junit.jupiter.api.Test;
import org.springframework.core.env.MapPropertySource;
import org.springframework.core.env.StandardEnvironment;

/** #132: a production start refuses a demo default secret; every other profile keeps working. */
class ProductionSecretGuardTest {

    private static StandardEnvironment env(String profile, Map<String, Object> props) {
        var env = new StandardEnvironment();
        if (profile != null) {
            env.setActiveProfiles(profile);
        }
        env.getPropertySources().addFirst(new MapPropertySource("test", props));
        return env;
    }

    @Test
    void productionWithTheDemoDatabasePasswordFailsNamingTheSetting() {
        var env = env("prod", Map.of("spring.datasource.password", "horus-demo"));
        var e = assertThrows(IllegalStateException.class, () -> ProductionSecretGuard.check(env));
        assertTrue(e.getMessage().contains("spring.datasource.password"), e.getMessage());
        assertTrue(!e.getMessage().contains("horus-demo"), "the secret itself must not be printed");
    }

    @Test
    void productionWithADemoClientSecretFails() {
        var env = env("production", Map.of("horus.services.client-secret", "horus-payments-svc-demo"));
        assertThrows(IllegalStateException.class, () -> ProductionSecretGuard.check(env));
    }

    @Test
    void productionWithANotASecretKeyFails() {
        var env = env("prod", Map.of("customer.rescreen.hash-key", "demo-rescreen-hash-key-NOT-A-SECRET"));
        assertThrows(IllegalStateException.class, () -> ProductionSecretGuard.check(env));
    }

    @Test
    void productionWithRealSecretsStarts() {
        var env = env("prod", Map.of("spring.datasource.password", "x7Qm2-real-vault-value", "horus.services.client-secret", "s3cr3t-from-vault"));
        assertDoesNotThrow(() -> ProductionSecretGuard.check(env));
    }

    @Test
    void devDemoAndComposeProfilesKeepTheirDemoSecrets() {
        for (String profile : new String[] {"dev", "simulator", "demo", null}) {
            var env = env(profile, Map.of("spring.datasource.password", "horus-demo", "horus.demo.password", "ops-demo-1"));
            assertDoesNotThrow(() -> ProductionSecretGuard.check(env), "profile " + profile);
        }
    }

    @Test
    void productionWinsWhenItIsActiveBesideAnotherProfile() {
        var env = new StandardEnvironment();
        env.setActiveProfiles("simulator", "prod");
        env.getPropertySources().addFirst(new MapPropertySource("t", Map.of("spring.datasource.password", "horus-demo")));
        assertThrows(IllegalStateException.class, () -> ProductionSecretGuard.check(env));
    }
}
