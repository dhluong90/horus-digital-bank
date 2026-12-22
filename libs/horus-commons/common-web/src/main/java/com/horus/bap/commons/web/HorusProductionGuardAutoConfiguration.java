package com.horus.bap.commons.web;

import org.springframework.beans.factory.InitializingBean;
import org.springframework.boot.autoconfigure.AutoConfiguration;
import org.springframework.context.annotation.Bean;
import org.springframework.core.env.Environment;

/** Runs {@link ProductionSecretGuard} when the context starts, in every service that uses common-web (#132). */
@AutoConfiguration
public class HorusProductionGuardAutoConfiguration {

    @Bean
    static InitializingBean horusProductionSecretGuard(Environment environment) {
        return () -> ProductionSecretGuard.check(environment);
    }
}
