package com.horus.bap.commons.web;

import static org.junit.jupiter.api.Assertions.assertDoesNotThrow;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.io.IOException;
import java.net.URISyntaxException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.HashMap;
import java.util.Map;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.springframework.core.env.MapPropertySource;
import org.springframework.core.env.StandardEnvironment;

/**
 * #575: outside a dev, demo or simulator profile the guard refuses mTLS stores that hold a certificate of
 * tools/gen-dev-mtls-certs.sh (OU=DEV-ONLY, or the older "HORUS dev mTLS CA" name). The fixtures in mtls-guard/ were made with
 * openssl and keytool the way the generator makes them; bank-* stand for a bank's own PKI.
 */
class ProductionSecretGuardDevCertificateTest {

    private static String fixture(String name) {
        try {
            return Path.of(ProductionSecretGuardDevCertificateTest.class.getResource("/mtls-guard/" + name).toURI()).toString();
        } catch (URISyntaxException e) {
            throw new IllegalStateException(e);
        }
    }

    private static StandardEnvironment env(String keyStore, String trustStore, String... profiles) {
        var props = new HashMap<String, Object>();
        props.put("horus.mtls.enabled", "true");
        props.put("horus.mtls.port", "8443");
        props.put("horus.mtls.key-store", fixture(keyStore));
        props.put("horus.mtls.trust-store", fixture(trustStore));
        props.put("horus.mtls.password-file", fixture("password"));
        return env(props, profiles);
    }

    private static StandardEnvironment env(Map<String, Object> props, String... profiles) {
        var env = new StandardEnvironment();
        env.getPropertySources().remove(StandardEnvironment.SYSTEM_ENVIRONMENT_PROPERTY_SOURCE_NAME);
        env.getPropertySources().remove(StandardEnvironment.SYSTEM_PROPERTIES_PROPERTY_SOURCE_NAME);
        env.setActiveProfiles(profiles);
        env.getPropertySources().addFirst(new MapPropertySource("test", props));
        return env;
    }

    private static String refusal(StandardEnvironment env) {
        return assertThrows(IllegalStateException.class, () -> ProductionSecretGuard.check(env)).getMessage();
    }

    @Test
    void productionWithTheDevKeyStoreAndTrustStoreIsRefusedNamingBothSettings() {
        String m = refusal(env("dev-keystore.p12", "dev-truststore.p12", "prod"));
        assertTrue(m.contains("horus.mtls.key-store"), m);
        assertTrue(m.contains("horus.mtls.trust-store"), m);
        assertFalse(m.contains("mtls-guard"), "the file path must not be printed");
        assertFalse(m.contains("DEV-ONLY mTLS CA"), "the subject must not be printed");
    }

    @Test
    void aBankKeyStoreWithTheDevTrustStoreIsRefusedForTheTrustStoreOnly() {
        String m = refusal(env("bank-keystore.p12", "dev-truststore.p12", "prod"));
        assertTrue(m.contains("horus.mtls.trust-store"), m);
        assertFalse(m.contains("horus.mtls.key-store"), m);
    }

    @Test
    void aTrustStoreFromBeforeTheMarkerIsRefusedByTheOldCaName() {
        String m = refusal(env("bank-keystore.p12", "legacy-truststore.p12", "prod"));
        assertTrue(m.contains("horus.mtls.trust-store"), m);
    }

    @Test
    void theBanksOwnCertificatesPass() {
        assertDoesNotThrow(() -> ProductionSecretGuard.check(env("bank-keystore.p12", "bank-truststore.p12", "prod")));
    }

    @Test
    void anUnknownProfileIsCheckedToo() {
        assertTrue(refusal(env("dev-keystore.p12", "dev-truststore.p12", "uat")).contains("horus.mtls.key-store"));
        assertTrue(refusal(env("dev-keystore.p12", "dev-truststore.p12")).contains("horus.mtls.key-store"));
    }

    @Test
    void theDemoProfileStartsWithTheDevCertificates() {
        assertDoesNotThrow(() -> ProductionSecretGuard.check(env("dev-keystore.p12", "dev-truststore.p12", "demo")));
        assertDoesNotThrow(() -> ProductionSecretGuard.check(env("dev-keystore.p12", "dev-truststore.p12", "dev")));
        assertDoesNotThrow(() -> ProductionSecretGuard.check(env("dev-keystore.p12", "dev-truststore.p12", "simulator")));
    }

    @Test
    void aDemoProfileBesideProdDoesNotLetTheDevCertificatesThrough() {
        assertTrue(refusal(env("dev-keystore.p12", "dev-truststore.p12", "demo", "prod")).contains("horus.mtls.trust-store"));
    }

    @Test
    void aStoreThatCannotBeOpenedIsRefused(@TempDir Path dir) throws IOException {
        Path wrongPassword = Files.writeString(dir.resolve("password"), "not-the-store-password");
        var props = new HashMap<String, Object>();
        props.put("horus.mtls.enabled", "true");
        props.put("horus.mtls.key-store", fixture("bank-keystore.p12"));
        props.put("horus.mtls.trust-store", dir.resolve("missing.p12").toString());
        props.put("horus.mtls.password-file", wrongPassword.toString());
        String m = refusal(env(props, "prod"));
        assertTrue(m.contains("horus.mtls.key-store"), m);
        assertTrue(m.contains("horus.mtls.trust-store"), m);
    }

    @Test
    void withMtlsOffTheStoresAreNotRead() {
        var props = new HashMap<String, Object>();
        props.put("horus.mtls.enabled", "false");
        props.put("horus.mtls.key-store", fixture("dev-keystore.p12"));
        props.put("horus.mtls.trust-store", fixture("dev-truststore.p12"));
        assertDoesNotThrow(() -> ProductionSecretGuard.check(env(props, "prod")));
    }
}
