package com.horus.bap.payments.config;

import com.horus.bap.payments.domain.model.ops.MoneyCase;
import com.horus.bap.payments.domain.model.ops.RepairCase;
import java.time.Clock;
import java.time.Duration;
import java.time.Instant;

/**
 * How old a case is and whether it is late, so the queue can show the oldest first and mark a breach. A repair case is late when it is
 * not done and older than the target of its kind ({@code payments.ops.sla}); a money case is late when its due time has passed.
 */
public class OpsSla {

    /** @param ageSeconds how long the case has been open (until it was decided, when it was); @param dueAt when it is due; @param breached it is late */
    public record Ageing(long ageSeconds, Instant dueAt, boolean breached) {
    }

    private final OpsProperties.Sla sla;
    private final Clock clock;

    public OpsSla(OpsProperties props, Clock clock) {
        this.sla = props.sla();
        this.clock = clock;
    }

    public Ageing repair(RepairCase c) {
        Instant due = c.openedAt().plus(sla.repairTarget(c.kind()));
        Instant end = c.status() == RepairCase.Status.DONE && c.decidedAt() != null ? c.decidedAt() : clock.instant();
        return new Ageing(Math.max(0, Duration.between(c.openedAt(), end).toSeconds()), due, end.isAfter(due));
    }

    public Ageing moneyCase(MoneyCase m) {
        Instant now = clock.instant();
        return new Ageing(Math.max(0, Duration.between(m.createdAt(), now).toSeconds()), m.dueAt(), now.isAfter(m.dueAt()));
    }
}
