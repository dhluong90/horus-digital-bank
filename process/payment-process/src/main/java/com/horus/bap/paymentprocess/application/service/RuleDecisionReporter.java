package com.horus.bap.paymentprocess.application.service;

import com.horus.bap.paymentprocess.application.port.in.RuleDecisionSteps;
import com.horus.bap.paymentprocess.application.port.out.LoggedDecisionLookup;
import com.horus.bap.paymentprocess.application.port.out.RuleDecisionOutbox;
import com.horus.bap.paymentprocess.domain.model.RuleDecisionRecord;
import java.time.Clock;
import java.util.Optional;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

/**
 * Queues each rule decision of a payment in the same transaction as the step that took it (#329). The post to payments happens later, from
 * {@link RuleDecisionRelay}, so no HTTP call is made inside a transaction.
 */
public class RuleDecisionReporter implements RuleDecisionSteps {

    private static final Logger LOG = LoggerFactory.getLogger(RuleDecisionReporter.class);

    private final LoggedDecisionLookup log;
    private final RuleDecisionOutbox outbox;
    private final Clock clock;

    public RuleDecisionReporter(LoggedDecisionLookup log, RuleDecisionOutbox outbox, Clock clock) {
        this.log = log;
        this.outbox = outbox;
        this.clock = clock;
    }

    @Override
    public boolean report(String tenantId, String paymentId, String stage, String decisionId) {
        if (blank(paymentId) || blank(stage) || blank(decisionId)) {
            LOG.warn("rule decision not reported: payment, stage or decision id missing (stage={})", stage);
            return false;
        }
        Optional<LoggedDecisionLookup.Logged> logged = log.find(tenantId, decisionId);
        if (logged.isEmpty() || logged.get().version() < 1) {
            LOG.warn("rule decision {} not reported: the decision log has no versioned record of it (stage={})", decisionId, stage);
            return false;
        }
        LoggedDecisionLookup.Logged d = logged.get();
        RuleDecisionRecord record = new RuleDecisionRecord(tenantId, paymentId, RuleDecisionRecord.keyOf(stage, decisionId), stage, d.ruleSet(),
                d.version(), d.ruleId(), d.outcome() == null || d.outcome().isBlank() ? "UNKNOWN" : d.outcome(), null, d.publishedAt(),
                d.decidedAt() == null ? clock.instant() : d.decidedAt());
        return outbox.enqueue(record, clock.instant());
    }

    private static boolean blank(String s) {
        return s == null || s.isBlank();
    }
}
