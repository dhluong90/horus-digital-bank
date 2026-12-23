package com.horus.bap.commons.web.mtls;

import static org.junit.jupiter.api.Assertions.assertDoesNotThrow;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertSame;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.net.URISyntaxException;
import java.nio.file.Path;
import java.util.HashMap;
import java.util.Map;
import java.util.concurrent.atomic.AtomicReference;
import javax.net.ssl.SSLContext;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.boot.SpringApplication;
import org.springframework.boot.WebApplicationType;
import org.springframework.boot.context.properties.bind.Binder;
import org.springframework.context.ConfigurableApplicationContext;
import org.springframework.context.annotation.Configuration;
import org.springframework.core.env.Environment;

/**
 * #575 with #129: the production guard (an ApplicationEnvironmentPreparedEvent listener from spring.factories) and the mTLS
 * listener auto-configuration read the same stores at different moments. Under the demo profile the guard does not open them and
 * the listener builds its SSL context from the dev certificates as before; under prod the guard stops the start before any bean,
 * so the listener never binds a dev certificate. The guard never changes the JVM default SSL context.
 */
class MtlsAndProductionGuardTest {

    static final AtomicReference<SSLContext> BUILT = new AtomicReference<>();

    /** Builds the client context the way the auto-configuration does, without making it the JVM default in a test. */
    @Configuration(proxyBeanMethods = false)
    static class ListenerStandIn {
        ListenerStandIn(Environment env) throws Exception {
            MtlsProperties p = Binder.get(env).bind("horus.mtls", MtlsProperties.class).get();
            BUILT.set(MtlsListenerAutoConfiguration.clientContext(p));
            MtlsListenerAutoConfiguration.connector(p, new String(p.keyPassword()), new String(p.trustPassword()));
        }
    }

    private static String fixture(String name) {
        try {
            return Path.of(MtlsAndProductionGuardTest.class.getResource("/mtls-guard/" + name).toURI()).toString();
        } catch (URISyntaxException e) {
            throw new IllegalStateException(e);
        }
    }

    private static SpringApplication app(String profile) {
        var app = new SpringApplication(ListenerStandIn.class);
        app.setWebApplicationType(WebApplicationType.NONE);
        Map<String, Object> props = new HashMap<>();
        props.put("horus.mtls.enabled", "true");
        props.put("horus.mtls.port", "8443");
        props.put("horus.mtls.key-store", fixture("dev-keystore.p12"));
        props.put("horus.mtls.trust-store", fixture("dev-truststore.p12"));
        props.put("horus.mtls.password-file", fixture("password"));
        props.put("horus.mtls.allowed-callers", "payments-bff");
        app.setDefaultProperties(props);
        app.setAdditionalProfiles(profile);
        return app;
    }

    @BeforeEach
    void reset() {
        BUILT.set(null);
    }

    @Test
    void underTheDemoProfileTheGuardLetsTheListenerBuildItsContextFromTheDevCertificates() throws Exception {
        SSLContext before = SSLContext.getDefault();
        assertDoesNotThrow(() -> {
            try (ConfigurableApplicationContext ctx = app("demo").run()) {
                assertNotNull(BUILT.get());
                assertEquals("TLS", BUILT.get().getProtocol());
            }
        });
        assertSame(before, SSLContext.getDefault(), "the guard must not change the JVM default SSL context");
    }

    @Test
    void underProdTheGuardStopsTheStartBeforeTheListenerReadsADevCertificate() {
        var failure = assertThrows(IllegalStateException.class, () -> app("prod").run());
        assertTrue(failure.getMessage().contains("horus.mtls.trust-store"), failure.getMessage());
        assertFalse(BUILT.get() != null, "the listener must not have built a context from the dev certificates");
    }
}
