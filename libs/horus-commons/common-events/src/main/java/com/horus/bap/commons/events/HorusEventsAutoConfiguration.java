package com.horus.bap.commons.events;

import org.springframework.boot.autoconfigure.AutoConfiguration;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.boot.context.properties.EnableConfigurationProperties;
import org.springframework.context.annotation.Bean;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.kafka.config.TopicBuilder;
import org.springframework.kafka.core.KafkaTemplate;
import org.springframework.scheduling.annotation.EnableScheduling;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.support.TransactionTemplate;
import tools.jackson.databind.ObjectMapper;

/** Outbox and relay, switched on by {@code horus.events.topic}. */
@AutoConfiguration
@ConditionalOnProperty(prefix = "horus.events", name = "topic")
@EnableConfigurationProperties(EventsProperties.class)
@EnableScheduling
public class HorusEventsAutoConfiguration {

    @Bean
    Outbox outbox(JdbcClient jdbc, ObjectMapper json, EventsProperties props) {
        return new Outbox(jdbc, json, props.outboxTable(), props.topic(), props.source());
    }

    @Bean
    @ConditionalOnProperty(prefix = "horus.events", name = "relay-enabled", havingValue = "true", matchIfMissing = true)
    org.apache.kafka.clients.admin.NewTopic eventsTopic(EventsProperties props) {
        return TopicBuilder.name(props.topic()).partitions(1).replicas(1).build();
    }

    @Bean
    @ConditionalOnProperty(prefix = "horus.events", name = "relay-enabled", havingValue = "true", matchIfMissing = true)
    OutboxRelay outboxRelay(JdbcClient jdbc, KafkaTemplate<String, String> kafka, PlatformTransactionManager tm, EventsProperties props) {
        return new OutboxRelay(jdbc, kafka, new TransactionTemplate(tm), props.outboxTable(), props.batchSize(), props.orderColumn());
    }
}
