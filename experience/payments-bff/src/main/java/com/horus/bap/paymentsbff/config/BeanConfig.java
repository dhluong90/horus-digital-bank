package com.horus.bap.paymentsbff.config;

import com.horus.bap.paymentsbff.adapter.in.kafka.PaymentEventListener;
import com.horus.bap.paymentsbff.adapter.out.paymentprocess.RestPaymentProcess;
import com.horus.bap.paymentsbff.application.port.in.PaymentUpdates;
import com.horus.bap.paymentsbff.application.port.in.PaymentsUseCase;
import com.horus.bap.paymentsbff.application.port.out.PaymentProcess;
import com.horus.bap.paymentsbff.application.service.PaymentUpdateHub;
import com.horus.bap.paymentsbff.application.service.PaymentsService;
import org.springframework.boot.context.properties.EnableConfigurationProperties;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.http.client.JdkClientHttpRequestFactory;
import org.springframework.scheduling.annotation.EnableScheduling;
import org.springframework.web.client.RestClient;
import tools.jackson.databind.ObjectMapper;

@Configuration
@EnableScheduling
@EnableConfigurationProperties(ProcessProperties.class)
class BeanConfig {

    @Bean
    PaymentProcess paymentProcess(ProcessProperties props, ObjectMapper json) {
        var factory = new JdkClientHttpRequestFactory();
        factory.setReadTimeout(props.readTimeout());
        return new RestPaymentProcess(RestClient.builder().baseUrl(props.url()).requestFactory(factory).build(), json);
    }

    @Bean
    PaymentsUseCase paymentsUseCase(PaymentProcess process) {
        return new PaymentsService(process);
    }

    @Bean
    PaymentUpdates paymentUpdates() {
        return new PaymentUpdateHub();
    }

    @Bean
    PaymentEventListener paymentEventListener(ObjectMapper json, PaymentUpdates updates) {
        return new PaymentEventListener(json, updates);
    }
}
