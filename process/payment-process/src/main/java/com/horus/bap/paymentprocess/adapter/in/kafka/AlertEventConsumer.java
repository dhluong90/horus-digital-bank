package com.horus.bap.paymentprocess.adapter.in.kafka;

import com.horus.bap.paymentprocess.application.service.AlertNotifier;
import org.springframework.kafka.annotation.KafkaListener;

/** Kafka consumer for {@code payments.alert.raised.v1}: tells the customer the alerts the alert list does not show (#313, #314). */
public class AlertEventConsumer {

    private final AlertNotifier notifier;

    public AlertEventConsumer(AlertNotifier notifier) {
        this.notifier = notifier;
    }

    @KafkaListener(
            topics = "${payment-process.events.topic:payments.events.v1}",
            groupId = "${payment-process.alert-notify.group-id:payment-process-alerts}",
            properties = {"allow.auto.create.topics=false"})
    public void onMessage(String payload) {
        notifier.handleMessage(payload);
    }
}
