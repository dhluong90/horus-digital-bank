package com.horus.bap.payments.adapter.in.scheduler;

import com.horus.bap.payments.application.service.DailyMatchService;
import org.springframework.scheduling.annotation.Scheduled;

/** Looks every minute (setting) whether a day is due for the daily match with the hub (#734). */
public class DailyMatchJob {

    private final DailyMatchService daily;

    public DailyMatchJob(DailyMatchService daily) {
        this.daily = daily;
    }

    @Scheduled(initialDelayString = "${payments.ops.match-schedule.initial-delay:PT30S}",
            fixedDelayString = "${payments.ops.match-schedule.tick:PT1M}")
    public void run() {
        daily.tick();
    }
}
