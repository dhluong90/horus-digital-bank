package com.horus.bap.paymentprocess.adapter.in.scheduling;

import com.horus.bap.paymentprocess.application.service.RuleDecisionRelay;
import java.time.Duration;
import java.util.concurrent.Executors;
import java.util.concurrent.ScheduledExecutorService;
import java.util.concurrent.TimeUnit;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

/** Runs {@link RuleDecisionRelay} on one thread every interval (#329). A failed pass is logged and the next pass runs as planned. */
public class RuleDecisionSweep {

    private static final Logger LOG = LoggerFactory.getLogger(RuleDecisionSweep.class);

    private final RuleDecisionRelay relay;
    private final Duration interval;
    private final int batch;
    private final RuleDecisionDeadGauge deadGauge;
    private ScheduledExecutorService executor;

    public RuleDecisionSweep(RuleDecisionRelay relay, Duration interval, int batch, RuleDecisionDeadGauge deadGauge) {
        this.relay = relay;
        this.deadGauge = deadGauge;
        this.interval = interval;
        this.batch = batch;
    }

    public void start() {
        executor = Executors.newSingleThreadScheduledExecutor(r -> {
            Thread t = new Thread(r, "rule-decision-relay");
            t.setDaemon(true);
            return t;
        });
        executor.scheduleWithFixedDelay(this::run, interval.toMillis(), interval.toMillis(), TimeUnit.MILLISECONDS);
    }

    public void stop() {
        if (executor != null) {
            executor.shutdownNow();
        }
    }

    void run() {
        try {
            relay.relay(batch);
        } catch (RuntimeException e) {
            LOG.warn("rule decision relay pass failed, it will run again: {}", e.toString());
        }
        try {
            deadGauge.refresh();
        } catch (RuntimeException e) {
            LOG.warn("rule decision dead-letter gauge not refreshed: {}", e.toString());
        }
    }
}
