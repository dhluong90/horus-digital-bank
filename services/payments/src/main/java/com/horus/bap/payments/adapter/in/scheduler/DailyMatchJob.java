package com.horus.bap.payments.adapter.in.scheduler;

import com.horus.bap.payments.application.service.DailyMatchService;
import jakarta.annotation.PostConstruct;
import jakarta.annotation.PreDestroy;
import java.time.Duration;
import java.util.concurrent.Executors;
import java.util.concurrent.ScheduledExecutorService;
import java.util.concurrent.TimeUnit;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

/**
 * Looks every minute (setting) whether a day is due for the daily match with the hub (#734). It has a thread of its own: a slow hub report
 * must not delay the release of holds or the other sweeps, which share the application's scheduler.
 */
public class DailyMatchJob {

    private static final Logger LOG = LoggerFactory.getLogger(DailyMatchJob.class);

    private final DailyMatchService daily;
    private final Duration initialDelay;
    private final Duration tick;
    private ScheduledExecutorService thread;

    public DailyMatchJob(DailyMatchService daily, Duration initialDelay, Duration tick) {
        this.daily = daily;
        this.initialDelay = initialDelay;
        this.tick = tick;
    }

    @PostConstruct
    void start() {
        thread = Executors.newSingleThreadScheduledExecutor(r -> {
            Thread t = new Thread(r, "daily-match");
            t.setDaemon(true);
            return t;
        });
        thread.scheduleWithFixedDelay(this::run, initialDelay.toMillis(), tick.toMillis(), TimeUnit.MILLISECONDS);
    }

    @PreDestroy
    void stop() {
        thread.shutdownNow();
    }

    void run() {
        try {
            daily.tick();
        } catch (RuntimeException e) {
            LOG.error("the daily match look failed", e); // an uncaught error would end the schedule
        }
    }
}
