package com.horus.bap.payments.application.service;

import com.horus.bap.payments.application.port.in.RecallUseCase;
import com.horus.bap.payments.application.port.out.RecallStore;
import com.horus.bap.payments.application.port.out.Transactions;
import com.horus.bap.payments.config.M4Properties;
import java.time.Clock;
import java.time.Instant;
import java.util.List;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

/**
 * Asks the hub again for approved recalls it has not taken (#319, TR-PAY-RCL-05). A hub outage leaves a case APPROVED; without
 * this the customer's money stays out of reach until someone calls {@code :send} by hand. The claim is a short transaction with
 * {@code FOR UPDATE SKIP LOCKED} that moves each case's next attempt a lease ahead, so replicas never take the same case; the
 * hub is called after it commits, through the same {@code send} as the first try (the case id is the hub's key, so a repeat after
 * a lost answer asks once). Each failure waits longer; after the allowed attempts the case is marked stuck and
 * {@code payments.recall.stuck.v1} tells an operator. Running it twice at once, or on a case already sent, changes nothing.
 */
public class RecallSendSweeper {

    private static final Logger LOG = LoggerFactory.getLogger(RecallSendSweeper.class);
    private static final String CORRELATION = "recall-send-sweep";

    private final RecallStore store;
    private final RecallUseCase recalls;
    private final Transactions tx;
    private final Clock clock;
    private final M4Properties.RecallSend props;

    public RecallSendSweeper(RecallStore store, RecallUseCase recalls, Transactions tx, Clock clock, M4Properties.RecallSend props) {
        this.store = store;
        this.recalls = recalls;
        this.tx = tx;
        this.clock = clock;
        this.props = props;
    }

    /**
     * @return the number of cases the hub took in this run. The first hub that does not answer in time ends the run (ADR-0013): the
     * cases not yet called get their lease back, so the next run takes them at once instead of after the lease.
     */
    public int sweep() {
        Instant now = clock.instant();
        // The lease outlasts a slow hub call (the hub timeouts are below it, checked at start-up) and then yields to the backoff the send sets.
        Instant lease = now.plus(props.backoffMax());
        var due = tx.inTransaction(() -> store.claimDueSends(now, now.minus(props.grace()), lease, props.batch()));
        int sent = 0;
        for (int i = 0; i < due.size(); i++) {
            RecallStore.Due d = due.get(i);
            try {
                RecallUseCase.SendResult result = recalls.trySend(d.tenantId(), d.recallId(), CORRELATION);
                if (result.recall().status() != com.horus.bap.payments.domain.model.Recall.Status.APPROVED) {
                    sent++;
                }
                if (result.hubNoAnswer()) {
                    List<RecallStore.Due> untouched = due.subList(i + 1, due.size());
                    tx.inTransaction(() -> {
                        store.releaseLeases(untouched, clock.instant());
                        return null;
                    });
                    LOG.warn("the hub did not answer; {} recall(s) left for the next sweep", untouched.size());
                    break;
                }
            } catch (RuntimeException e) {
                // Only the kind of failure and the ids: the message of a client exception can carry what the hub sent back.
                LOG.warn("recall {} of tenant {} not sent in this sweep ({})", d.recallId(), d.tenantId(), e.getClass().getSimpleName());
            }
        }
        return sent;
    }
}
