package com.horus.bap.payments.application.service;

import com.horus.bap.payments.application.port.in.RecallUseCase;
import com.horus.bap.payments.application.port.out.RecallStore;
import com.horus.bap.payments.application.port.out.Transactions;
import com.horus.bap.payments.config.M4Properties;
import java.time.Clock;
import java.time.Instant;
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

    /** @return the number of cases the hub took in this run */
    public int sweep() {
        Instant now = clock.instant();
        // The lease outlasts a slow hub call and then yields to the backoff the send itself sets on a failure.
        Instant lease = now.plus(props.backoffMax());
        var due = tx.inTransaction(() -> store.claimDueSends(now, now.minus(props.grace()), lease, props.batch()));
        int sent = 0;
        for (RecallStore.Due d : due) {
            try {
                if (recalls.send(d.tenantId(), d.recallId(), CORRELATION).status() != com.horus.bap.payments.domain.model.Recall.Status.APPROVED) {
                    sent++;
                }
            } catch (RuntimeException e) {
                LOG.warn("recall {} of tenant {} not sent in this sweep: {}", d.recallId(), d.tenantId(), e.getMessage());
            }
        }
        return sent;
    }
}
