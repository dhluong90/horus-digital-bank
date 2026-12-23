package com.horus.bap.commons.web;

import org.springframework.boot.context.event.ApplicationEnvironmentPreparedEvent;
import org.springframework.context.ApplicationListener;
import org.springframework.core.Ordered;

/**
 * Runs {@link ProductionSecretGuard} as soon as the environment is prepared, in every service that uses common-web (#132).
 *
 * <p>Registered in {@code META-INF/spring.factories}, so it runs before the context is created: no bean exists yet and neither
 * Flyway nor a datasource has connected with a demo credential. It is ordered last so the profiles and the config files have
 * already been applied.
 */
public final class ProductionSecretGuardListener implements ApplicationListener<ApplicationEnvironmentPreparedEvent>, Ordered {

    @Override
    public void onApplicationEvent(ApplicationEnvironmentPreparedEvent event) {
        ProductionSecretGuard.check(event.getEnvironment());
    }

    @Override
    public int getOrder() {
        return Ordered.LOWEST_PRECEDENCE;
    }
}
