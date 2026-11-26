package @PKG@.config;

import @PKG@.application.port.in.PingUseCase;
import @PKG@.application.port.out.DownstreamPingPort;
import @PKG@.application.service.PingService;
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
