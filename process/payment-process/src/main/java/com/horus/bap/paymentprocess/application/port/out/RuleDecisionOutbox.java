package com.horus.bap.paymentprocess.application.port.out;

import com.horus.bap.paymentprocess.domain.model.RuleDecisionRecord;
import java.time.Duration;
import java.time.Instant;
import java.util.List;

/** The rule decisions waiting to be posted to payments, kept in this service's database so a decision is never lost between commit and post. */
public interface RuleDecisionOutbox {

    /** A row taken for sending: its decision and how many posts were already tried. */
    record Due(RuleDecisionRecord decision, int attempts) {
    }

    /** Adds the decision in the caller's transaction; false when the same decision key was already queued. */
    boolean enqueue(RuleDecisionRecord decision, Instant now);

    /** Takes up to {@code limit} due rows and pushes their next attempt out by {@code lease}, so two relays never send one row. */
    List<Due> claimDue(int limit, Duration lease, Instant now);

    void markSent(RuleDecisionRecord decision, Instant now);

    void markRetry(RuleDecisionRecord decision, int attempts, Instant nextAttemptAt, String error);

    void markDead(RuleDecisionRecord decision, int attempts, String error);

    /** How many rows are dead-lettered, per tenant that has any; read by the metric an alert watches. */
    java.util.Map<String, Integer> deadCounts();
}
