package com.horus.bap.customer.config;

import com.horus.bap.customer.application.port.in.PingUseCase;
import com.horus.bap.customer.application.port.out.DownstreamPingPort;
import com.horus.bap.customer.application.service.PingService;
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
