package com.horus.bap.paymentprocess.adapter.in.scheduling;

import com.horus.bap.paymentprocess.application.port.out.OccurrenceStarts;
import io.micrometer.core.instrument.MeterRegistry;
import io.micrometer.core.instrument.MultiGauge;
import io.micrometer.core.instrument.Tags;

/**
 * Gauge {@code payment.plan_occurrences.unstarted} per tenant: later payments of repeating plans whose day came and that have no payment yet
 * (#732). A start takes a moment, so an alert fires when it stays above zero. {@link #refresh()} runs after each sweep.
 */
public class UnstartedOccurrencesGauge {

    static final String NAME = "payment.plan_occurrences.unstarted";

    private final OccurrenceStarts starts;
    private final MultiGauge gauge;

    public UnstartedOccurrencesGauge(OccurrenceStarts starts, MeterRegistry registry) {
        this.starts = starts;
        this.gauge = MultiGauge.builder(NAME).description("Later payments of repeating plans whose day came and that did not start yet")
                .register(registry);
    }

    public void refresh() {
        gauge.register(starts.unstarted().entrySet().stream().map(e -> MultiGauge.Row.of(Tags.of("tenant", e.getKey()), e.getValue())).toList(),
                true);
    }
}
