package com.horus.bap.paymentprocess.adapter.in.kafka;

import com.horus.bap.paymentprocess.application.service.OrderEventCorrelator;
import org.springframework.kafka.annotation.KafkaListener;

/** Kafka consumer for {@code payments.order.*} events, delegating correlation and retry to {@link OrderEventCorrelator}. */
public class OrderEventConsumer {

    private final OrderEventCorrelator correlator;

    public OrderEventConsumer(OrderEventCorrelator correlator) {
        this.correlator = correlator;
    }

    @KafkaListener(
            topics = "${payment-process.events.topic:payments.events.v1}",
            groupId = "${payment-process.events.group-id:payment-process}",
            properties = {"allow.auto.create.topics=false"})
    public void onMessage(String payload) {
        correlator.handleMessage(payload);
    }
}
