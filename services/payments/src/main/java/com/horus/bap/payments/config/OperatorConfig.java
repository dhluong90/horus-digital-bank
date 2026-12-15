package com.horus.bap.payments.config;

import org.springframework.boot.context.properties.EnableConfigurationProperties;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;

@Configuration
@EnableConfigurationProperties(OperatorProperties.class)
class OperatorConfig {

    @Bean
    OperatorSession operatorSession(OperatorProperties props) {
        return new OperatorSession(props);
    }
}
