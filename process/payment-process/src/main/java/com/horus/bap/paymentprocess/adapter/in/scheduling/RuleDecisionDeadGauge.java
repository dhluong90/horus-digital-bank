package com.horus.bap.paymentprocess.adapter.in.scheduling;

import com.horus.bap.paymentprocess.application.port.out.RuleDecisionOutbox;
import io.micrometer.core.instrument.MultiGauge;
import io.micrometer.core.instrument.MeterRegistry;
import io.micrometer.core.instrument.Tags;
import java.util.List;
import java.util.Map;

/**
 * Gauge {@code payment.rule_decisions.dead} per tenant: how many rule decisions are dead-lettered. An alert fires when it is above zero, since a
 * dead letter is otherwise silent (#329). {@link #refresh()} runs after each relay pass; a tenant whose rows were re-queued drops to zero.
 */
public class RuleDecisionDeadGauge {

    static final String NAME = "payment.rule_decisions.dead";

    private final RuleDecisionOutbox outbox;
    private final MultiGauge gauge;

    public RuleDecisionDeadGauge(RuleDecisionOutbox outbox, MeterRegistry registry) {
        this.outbox = outbox;
        this.gauge = MultiGauge.builder(NAME).description("Rule decisions dead-lettered and waiting for an operator").register(registry);
    }

    public void refresh() {
        Map<String, Integer> counts = outbox.deadCounts();
        gauge.register(counts.entrySet().stream()
                .map(e -> MultiGauge.Row.of(Tags.of("tenant", e.getKey()), e.getValue()))
                .toList(), true);
    }
}
