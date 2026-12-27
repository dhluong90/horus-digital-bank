package com.horus.bap.payments.application.service;

import com.horus.bap.commons.web.ProblemException;
import com.horus.bap.payments.application.port.in.MatchUseCase;
import com.horus.bap.payments.application.port.out.MatchScheduleStore;
import com.horus.bap.payments.config.MatchScheduleProperties;
import com.horus.bap.payments.domain.model.ops.OpsActor;
import java.time.Clock;
import java.time.Instant;
import java.time.LocalDate;
import java.time.ZoneId;
import java.util.Optional;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

/**
 * The daily match with the hub (#734). At the set time of day in the bank's time zone the day before is matched, as the system. A copy of
 * the service that was down catches up (at most {@code catchUpDays} days, never before the timer first saw the tenant). A report that is
 * missing or not complete is tried again; past {@code giveUpAfter} the day shows as "did not run". Every copy of the service runs this;
 * a day is owned by one copy at a time through the store, and the match itself stores one run for the same report, so a manual start
 * beside the timer still gives one run.
 */
public class DailyMatchService {

    private static final Logger LOG = LoggerFactory.getLogger(DailyMatchService.class);
    private static final int MAX_PER_TICK = 10;

    private final MatchScheduleStore store;
    private final MatchScheduleStore.Tenants tenants;
    private final MatchUseCase match;
    private final MatchScheduleProperties props;
    private final Clock clock;
    private final ZoneId zone;

    public DailyMatchService(MatchScheduleStore store, MatchScheduleStore.Tenants tenants, MatchUseCase match, MatchScheduleProperties props,
                             Clock clock, ZoneId businessZone) {
        this.store = store;
        this.tenants = tenants;
        this.match = match;
        this.props = props;
        this.clock = clock;
        this.zone = businessZone;
    }

    /** One look at the clock: makes the due days known, then matches the ones this copy can take. Returns the runs it stored or confirmed. */
    public int tick() {
        if (!props.enabled()) {
            return 0;
        }
        int done = 0;
        for (String tenant : tenants.tenants()) {
            try {
                done += tick(tenant);
            } catch (RuntimeException e) {
                LOG.warn("daily match of tenant {} failed this time: {}", tenant, e.getMessage());
            }
        }
        return done;
    }

    private int tick(String tenant) {
        Instant now = clock.instant();
        Instant firstSeen = store.firstSeen(tenant, now);
        LocalDate today = now.atZone(zone).toLocalDate();
        for (int k = 1; k <= props.catchUpDays(); k++) {
            LocalDate day = today.minusDays(k);
            Instant dueAt = day.plusDays(1).atTime(props.time()).atZone(zone).toInstant();
            if (dueAt.isAfter(now) || dueAt.isBefore(firstSeen)) {
                continue;
            }
            if (store.ensure(tenant, day, dueAt, now) && !match.runs(tenant, day, null, 1).data().isEmpty()) {
                store.markDone(tenant, day, match.runs(tenant, day, null, 1).data().get(0).runId(), now); // an operator matched it already
            }
        }
        int done = 0;
        for (int i = 0; i < MAX_PER_TICK; i++) {
            Optional<MatchScheduleStore.Due> due = store.claim(tenant, clock.instant(), props.lease());
            if (due.isEmpty()) {
                break;
            }
            if (attempt(tenant, due.get())) {
                done++;
            }
        }
        return done;
    }

    private boolean attempt(String tenant, MatchScheduleStore.Due due) {
        try {
            var result = match.run(tenant, due.businessDate(), OpsActor.dailyMatch());
            if ("OPEN".equals(result.run().dayStatus())) {
                // The hub has not closed the day yet: what it reports is not the day's result.
                return fail(tenant, due, "the hub's report of the day is not closed yet", false);
            }
            store.succeeded(tenant, due.businessDate(), result.run().runId(), clock.instant());
            return true;
        } catch (ProblemException e) {
            return fail(tenant, due, e.code(), "CAPABILITY_NOT_SUPPORTED".equals(e.code()));
        } catch (RuntimeException e) {
            return fail(tenant, due, "the hub did not answer", false);
        }
    }

    private boolean fail(String tenant, MatchScheduleStore.Due due, String reason, boolean final_) {
        Instant now = clock.instant();
        if (final_ || !now.isBefore(due.dueAt().plus(props.giveUpAfter()))) {
            store.giveUp(tenant, due.businessDate(), reason, now);
            LOG.warn("the match of {} for tenant {} did not run: {}", due.businessDate(), tenant, reason);
        } else {
            store.retryLater(tenant, due.businessDate(), reason, now.plus(props.retryEvery()), now);
        }
        return false;
    }

    /** The days that did not run and have no run since, for the operations page. */
    public java.util.List<MatchScheduleStore.Missed> missed(String tenantId) {
        return store.missed(tenantId, 10);
    }
}
