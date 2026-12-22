package com.horus.bap.paymentprocess.application.service;

import com.horus.bap.paymentprocess.application.port.out.DownstreamUnavailableException;
import com.horus.bap.paymentprocess.application.port.out.RuleDecisionOutbox;
import com.horus.bap.paymentprocess.application.port.out.RuleDecisionSink;
import java.time.Clock;
import java.time.Duration;
import java.util.List;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

/**
 * Sends queued rule decisions to payments after the step committed (#329). Each pass takes rows with a lease, posts each one outside any
 * transaction, then records sent, retry (waiting longer each time) or dead letter after {@code maxAttempts}. A post is safe to repeat:
 * payments records one row per decision key and answers a repeat with 200.
 */
public class RuleDecisionRelay {

    private static final Logger LOG = LoggerFactory.getLogger(RuleDecisionRelay.class);

    private final RuleDecisionOutbox outbox;
    private final RuleDecisionSink sink;
    private final Clock clock;
    private final Duration lease;
    private final int maxAttempts;
    private final Duration initialBackoff;
    private final Duration maxBackoff;

    public RuleDecisionRelay(RuleDecisionOutbox outbox, RuleDecisionSink sink, Clock clock, Duration lease, int maxAttempts,
                             Duration initialBackoff, Duration maxBackoff) {
        this.outbox = outbox;
        this.sink = sink;
        this.clock = clock;
        this.lease = lease;
        this.maxAttempts = maxAttempts;
        this.initialBackoff = initialBackoff;
        this.maxBackoff = maxBackoff;
    }

    /** One pass; returns how many decisions payments now has. */
    public int relay(int batch) {
        List<RuleDecisionOutbox.Due> due = outbox.claimDue(batch, lease, clock.instant());
        int sent = 0;
        for (RuleDecisionOutbox.Due d : due) {
            int attempt = d.attempts() + 1;
            try {
                sink.post(d.decision());
                outbox.markSent(d.decision(), clock.instant());
                sent++;
            } catch (RuleDecisionSink.Rejected e) {
                LOG.error("rule decision {} refused by payments, dead-lettered: {}", d.decision().decisionKey(), e.getMessage());
                outbox.markDead(d.decision(), attempt, e.getMessage());
            } catch (RuntimeException e) {
                String why = e instanceof DownstreamUnavailableException ? e.getMessage() : e.toString();
                if (attempt >= maxAttempts) {
                    LOG.error("rule decision {} dead-lettered after {} attempts: {}", d.decision().decisionKey(), attempt, why);
                    outbox.markDead(d.decision(), attempt, why);
                } else {
                    outbox.markRetry(d.decision(), attempt, clock.instant().plus(backoff(attempt)), why);
                }
            }
        }
        return sent;
    }

    /** Doubles from {@code initialBackoff} on each attempt, up to {@code maxBackoff}. */
    Duration backoff(int attempt) {
        Duration wait = initialBackoff;
        for (int i = 1; i < attempt && wait.compareTo(maxBackoff) < 0; i++) {
            wait = wait.multipliedBy(2);
        }
        return wait.compareTo(maxBackoff) > 0 ? maxBackoff : wait;
    }
}
