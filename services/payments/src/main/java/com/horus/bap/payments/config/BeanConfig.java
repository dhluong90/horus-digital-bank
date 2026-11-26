package com.horus.bap.payments.config;

import com.horus.bap.payments.application.port.in.PingUseCase;
import com.horus.bap.payments.application.port.out.DownstreamPingPort;
import com.horus.bap.payments.application.service.PingService;
import java.util.List;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;

@Configuration
class BeanConfig {

    @Bean
    PingUseCase pingUseCase(List<DownstreamPingPort> downstreams) {
        return new PingService(downstreams);
    }
}
