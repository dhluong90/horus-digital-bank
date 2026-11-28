package com.horus.bap.customer.config;

import com.horus.bap.commons.web.Idempotency;
import com.horus.bap.commons.web.IdempotentExecutor;
import com.horus.bap.customer.adapter.out.persistence.JdbcCustomerStore;
import com.horus.bap.customer.application.port.out.CustomerStore;
import com.horus.bap.customer.application.service.CustomerService;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.support.TransactionTemplate;
import tools.jackson.databind.ObjectMapper;

@Configuration
class CustomerConfig {

    @Bean
    CustomerStore customerStore(JdbcClient jdbc) {
        return new JdbcCustomerStore(jdbc);
    }

    @Bean
    CustomerService customerService(CustomerStore store) {
        return new CustomerService(store);
    }

    @Bean
    IdempotentExecutor idempotentExecutor(JdbcClient jdbc, PlatformTransactionManager tm, ObjectMapper json) {
        return new IdempotentExecutor(new Idempotency(jdbc, "cus_idempotency"), new TransactionTemplate(tm), json);
    }
}
