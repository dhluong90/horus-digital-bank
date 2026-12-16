package com.horus.bap.paymentprocess.adapter.in.kafka;

import com.horus.bap.paymentprocess.application.service.OccurrenceStarter;
import org.springframework.kafka.annotation.KafkaListener;

/** Kafka consumer for {@code payments.standing-instruction.*} events: an occurrence whose day came starts a payment (#312). */
public class StandingInstructionEventConsumer {

    private final OccurrenceStarter starter;

    public StandingInstructionEventConsumer(OccurrenceStarter starter) {
        this.starter = starter;
    }

    @KafkaListener(
            topics = "${payment-process.events.topic:payments.events.v1}",
            groupId = "${payment-process.events.occurrence-group-id:payment-process-occurrences}",
            properties = {"allow.auto.create.topics=false"})
    public void onMessage(String payload) {
        starter.handleMessage(payload);
    }
}
