package com.horus.bap.commons.web;

import static org.junit.jupiter.api.Assertions.assertDoesNotThrow;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.util.Map;
import java.util.concurrent.atomic.AtomicBoolean;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.boot.SpringApplication;
import org.springframework.boot.WebApplicationType;
import org.springframework.context.ConfigurableApplicationContext;
import org.springframework.context.annotation.Configuration;

/**
 * An, should-fix 3: the guard runs when the environment is prepared, registered through spring.factories, so a service with a
 * demo secret stops before any bean is created and before Flyway or a datasource can connect with it.
 */
class ProductionSecretGuardListenerTest {

    static final AtomicBoolean BEAN_CREATED = new AtomicBoolean();

    /** Stands in for the first bean a service creates, such as the datasource or the Flyway migrator. */
    @Configuration(proxyBeanMethods = false)
    static class FirstBean {
        FirstBean() {
            BEAN_CREATED.set(true);
        }
    }

    @BeforeEach
    void reset() {
        BEAN_CREATED.set(false);
    }

    private static SpringApplication app(String profile) {
        var app = new SpringApplication(FirstBean.class);
        app.setWebApplicationType(WebApplicationType.NONE);
        app.setDefaultProperties(Map.of("spring.datasource.password", "horus-demo"));
        app.setAdditionalProfiles(profile);
        return app;
    }

    @Test
    void aDemoSecretUnderTheProdProfileStopsTheStartBeforeAnyBeanIsCreated() {
        var failure = assertThrows(IllegalStateException.class, () -> app("prod").run());
        assertTrue(failure.getMessage().contains("spring.datasource.password"), failure.getMessage());
        assertFalse(BEAN_CREATED.get(), "no bean may be created before the guard has run");
    }

    @Test
    void theDemoProfileStartsWithItsDemoSecret() {
        assertDoesNotThrow(() -> {
            try (ConfigurableApplicationContext ctx = app("demo").run()) {
                assertTrue(BEAN_CREATED.get());
            }
        });
    }
}
