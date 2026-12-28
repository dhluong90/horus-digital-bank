package com.horus.bap.paymentprocess.adapter.in.scheduling;

import com.horus.bap.paymentprocess.application.service.OccurrenceStarter;
import java.time.Duration;
import java.util.concurrent.Executors;
import java.util.concurrent.ScheduledExecutorService;
import java.util.concurrent.TimeUnit;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

/** Looks for occurrences whose start died after claiming and starts them again (#312). One thread; every pass is safe to repeat. */
public class OccurrenceSweep {

    private static final Logger LOG = LoggerFactory.getLogger(OccurrenceSweep.class);
    private static final int BATCH = 50;

    private final OccurrenceStarter starter;
    private final Duration interval;
    private final UnstartedOccurrencesGauge gauge;
    private ScheduledExecutorService executor;

    public OccurrenceSweep(OccurrenceStarter starter, Duration interval, UnstartedOccurrencesGauge gauge) {
        this.gauge = gauge;
        this.starter = starter;
        this.interval = interval;
    }

    public void start() {
        executor = Executors.newSingleThreadScheduledExecutor(r -> {
            Thread t = new Thread(r, "occurrence-sweep");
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
            int n = 0;
            int started;
            // Batch after batch while payments start, so a morning of missed plans is made up in minutes. When none starts, the bank is
            // probably still out: wait for the next run. A plan that failed is claimed again and does not come back before its lease ends.
            do {
                started = starter.recover(BATCH);
                n += started;
            } while (started > 0 && !Thread.currentThread().isInterrupted());
            if (n > 0) {
                LOG.info("recovered {} occurrence(s) whose start had died", n);
            }
            gauge.refresh();
        } catch (RuntimeException e) {
            LOG.warn("occurrence sweep failed, it will run again: {}", e.toString());
        }
    }
}
