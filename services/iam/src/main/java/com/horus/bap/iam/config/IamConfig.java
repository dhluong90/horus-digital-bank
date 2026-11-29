package com.horus.bap.iam.config;

import com.horus.bap.iam.adapter.out.persistence.JdbcDeviceStore;
import com.horus.bap.iam.application.port.in.DeviceQuery;
import com.horus.bap.iam.application.port.out.DeviceStore;
import com.horus.bap.iam.application.service.DeviceService;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.jdbc.core.simple.JdbcClient;

@Configuration
class IamConfig {

    @Bean
    DeviceStore deviceStore(JdbcClient jdbc) {
        return new JdbcDeviceStore(jdbc);
    }

    @Bean
    DeviceQuery deviceQuery(DeviceStore store) {
        return new DeviceService(store);
    }
}
