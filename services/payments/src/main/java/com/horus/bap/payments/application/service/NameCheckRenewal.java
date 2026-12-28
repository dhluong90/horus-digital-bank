package com.horus.bap.payments.application.service;

import com.horus.bap.payments.application.port.in.ProxyLookupUseCase;
import com.horus.bap.payments.application.port.out.NameCheckRenewalStore;
import com.horus.bap.payments.application.port.out.NameCheckRenewalStore.Renewal;
import com.horus.bap.payments.application.port.out.OrderV2Store;
import com.horus.bap.payments.application.port.out.PaymentHub;
import com.horus.bap.payments.application.port.out.PaymentHub.ProxyAnswer;
import com.horus.bap.payments.application.port.out.PaymentHub.ProxyFound;
import com.horus.bap.payments.application.port.out.PaymentHub.ProxyMissing;
import com.horus.bap.payments.application.port.out.ProxyLookupStore;
import com.horus.bap.payments.domain.model.ProxyLookup;
import com.horus.bap.payments.domain.model.v2.OrderStateV2;
import com.horus.bap.payments.domain.model.v2.PaymentOrderV2;
import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.util.Optional;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

/**
 * Looks the payee of a released PayNow payment up again, once, just before the payment is sent (#701, D-156). The hub's answer must name the
 * same registered name, bank and masked name as the check the customer confirmed; only the hub's reference and the end of the check are then
 * replaced. Anything else refuses, and nothing is sent. {@link #ask} calls the hub and runs outside any transaction; {@link #settle} runs in
 * the transaction that claims the order.
 */
public class NameCheckRenewal {

    /** What the customer, the event and the order read for every refusal; the real reason stays in the renewal record. */
    public static final String REFUSED_CODE = "PROXY_LOOKUP_EXPIRED";
    public static final String REFUSED_TEXT = "The name check timed out. Nothing was sent. Check the name again.";

    /** Why a renewal was refused; for the record, the log and the metric only. */
    public enum Reason {
        /** The check the customer confirmed has no full name, bank or masked name to compare with. */
        NOTHING_TO_COMPARE,
        /** The hub's answer lacks one of the values, or gives the full name masked. */
        ANSWER_INCOMPLETE,
        PAYEE_CHANGED,
        NOT_REGISTERED,
        NO_ANSWER,
        TRIES_USED,
        /** The new check had already ended when the order was claimed. */
        NEW_CHECK_ENDED,
        /** The one renewal was made before and has ended; there is no second one. */
        RENEWAL_ENDED,
        /** The bank or the customer stopped payments while the hub was asked. */
        PAYMENTS_STOPPED,
        /**
         * The stored check changed between the read and the claim. Of two calls with different keys the second can end here when the hub said
         * that the first sent nothing; that is safe, and the process uses one key.
         */
        CHECK_CHANGED
    }

    /** Told of each result once it is committed: a refusal's reason, or null for a renewal. */
    @FunctionalInterface
    public interface Observer {
        void settled(Reason refusal);
    }

    @FunctionalInterface
    public interface Pause {
        void sleep(Duration time);
    }

    /**
     * @param window no new try starts this long after the first one; with the hub's own timeout it must stay below the time the process waits
     *               before it hands an unsent payment to a person
     * @param pause  time between two tries
     */
    public record Tries(Duration window, Duration pause) {
    }

    /** What {@link #ask} found: a refusal, a renewal made earlier, or a new answer of the hub that names the same payee. */
    public record Asked(ProxyLookup read, Reason refusal, boolean reuse, String newReference, Instant newEnd) {
        private static Asked refused(ProxyLookup read, Reason why) {
            return new Asked(read, why, false, null, null);
        }

        /** The same answer, refused because payments are stopped now; an earlier refusal keeps its reason. */
        Asked stopped() {
            return refusal != null ? this : new Asked(read, Reason.PAYMENTS_STOPPED, reuse, newReference, newEnd);
        }
    }

    private static final Logger LOG = LoggerFactory.getLogger(NameCheckRenewal.class);

    private final OrderV2Store orders;
    private final ProxyLookupStore lookups;
    private final ProxyLookupUseCase budget;
    private final NameCheckRenewalStore renewals;
    private final PaymentHub hub;
    private final OrderV2Policy policy;
    private final Tries tries;
    private final Clock clock;
    private final Pause pause;
    private final Observer observer;

    public NameCheckRenewal(OrderV2Store orders, ProxyLookupStore lookups, ProxyLookupUseCase budget, NameCheckRenewalStore renewals,
                            PaymentHub hub, OrderV2Policy policy, Tries tries, Clock clock, Pause pause, Observer observer) {
        this.orders = orders;
        this.lookups = lookups;
        this.budget = budget;
        this.renewals = renewals;
        this.hub = hub;
        this.policy = policy;
        this.tries = tries;
        this.clock = clock;
        this.pause = pause;
        this.observer = observer;
    }

    /**
     * Whether the payment of this lookup is sent on a renewed check: empty where today's rule stays (not released, or a payment that is never
     * renewed), false when it was released but could only be refused.
     */
    public Optional<Boolean> renewable(String tenantId, String lookupId) {
        return renewals.paymentOf(tenantId, lookupId).flatMap(id -> orders.find(tenantId, id)).flatMap(o -> released(o)
                .map(l -> l.comparable() && !renewalEnded(o)));
    }

    private boolean renewalEnded(PaymentOrderV2 order) {
        return renewals.renewed(order.tenantId(), order.paymentId()).filter(r -> !clock.instant().isBefore(r.newEnd())).isPresent();
    }

    /** True for a payment whose check could be renewed if the bank let it go. */
    static boolean couldRenew(OrderV2Policy policy, String paymentType, String creditorKind, String partyId, ProxyLookup l) {
        return "PROXY".equals(creditorKind) && policy.nameCheckRequired(paymentType) && l.confirmedAtTheHub() && partyId.equals(l.partyId());
    }

    /** The lookup of a released payment this class is responsible for; empty for every other payment. */
    private Optional<ProxyLookup> released(PaymentOrderV2 order) {
        if (!"PROXY".equals(order.creditorKind()) || order.creditorField("proxyLookupId") == null) {
            return Optional.empty();
        }
        return lookups.find(order.tenantId(), order.creditorField("proxyLookupId"))
                .filter(l -> couldRenew(policy, order.paymentType(), order.creditorKind(), order.partyId(), l))
                .filter(l -> renewals.released(order.tenantId(), order.paymentId(), order.partyId()));
    }

    /** Whether the order, about to be claimed, needs an answer of {@link #ask} first. */
    boolean due(PaymentOrderV2 order) {
        return order.status() == OrderStateV2.AUTHORISED && order.submission() == null && released(order).isPresent();
    }

    /** Asks the hub, outside any transaction. Empty for a payment that keeps today's rule or was handed to the hub already. */
    Optional<Asked> ask(PaymentOrderV2 order) {
        if (order.status() != OrderStateV2.AUTHORISED || order.submission() != null) {
            return Optional.empty();
        }
        return released(order).map(l -> ask(order, l));
    }

    private Asked ask(PaymentOrderV2 order, ProxyLookup l) {
        Optional<Renewal> made = renewals.renewed(order.tenantId(), order.paymentId());
        if (made.isPresent()) {
            // The hub said that nothing was sent after the renewal: the same reference is used again, without another question.
            return new Asked(l, null, true, made.get().newReference(), made.get().newEnd());
        }
        if (!l.comparable()) {
            return Asked.refused(l, Reason.NOTHING_TO_COMPARE);
        }
        Instant stop = clock.instant().plus(tries.window());
        while (true) {
            if (!budget.spendRecheck(order.tenantId(), order.paymentId())) {
                return Asked.refused(l, Reason.TRIES_USED);
            }
            Optional<Asked> answer = tryOnce(order, l);
            if (answer.isPresent()) {
                return answer.get();
            }
            if (!clock.instant().plus(tries.pause()).isBefore(stop)) {
                return Asked.refused(l, Reason.NO_ANSWER);
            }
            pause.sleep(tries.pause());
        }
    }

    /** One question; empty when the hub did not answer it. */
    private Optional<Asked> tryOnce(PaymentOrderV2 order, ProxyLookup l) {
        ProxyAnswer answer;
        try {
            answer = hub.lookupProxy(order.tenantId(), l.proxyType(), l.proxyValue());
        } catch (RuntimeException e) {
            LOG.warn("payment {}: the hub did not answer the renewal of the name check ({})", order.paymentId(), e.getClass().getSimpleName());
            return Optional.empty();
        }
        return switch (answer) {
            case ProxyFound f -> Optional.of(compare(l, f));
            case ProxyMissing m -> Optional.of(Asked.refused(l, Reason.NOT_REGISTERED));
            case PaymentHub.ProxyThrottled t -> Optional.empty();
        };
    }

    private Asked compare(ProxyLookup l, ProxyFound f) {
        if (f.hubLookupId() == null || f.hubLookupId().isBlank() || f.expiresAt() == null
                || !ProxyLookup.comparable(f.registeredName(), f.bankCode(), f.maskedName())) {
            return Asked.refused(l, Reason.ANSWER_INCOMPLETE);
        }
        if (!l.samePayee(f.registeredName(), f.bankCode(), f.maskedName())) {
            return Asked.refused(l, Reason.PAYEE_CHANGED);
        }
        Instant ours = budget.defaultExpiry();
        return new Asked(l, null, false, f.hubLookupId(), f.expiresAt().isBefore(ours) ? f.expiresAt() : ours);
    }

    /**
     * In the transaction that claims the locked order: locks the lookup, looks at it again and stores the new reference and end, or records why
     * the payment is refused. The caller ends the order on a refusal.
     *
     * @return the refusal, or empty when the stored lookup now carries the reference that was compared
     */
    Optional<Reason> settle(PaymentOrderV2 order, String submitKey, Asked asked, Instant now) {
        ProxyLookup read = asked.read();
        ProxyLookup l = lookups.findForUpdate(order.tenantId(), read.lookupId()).orElse(null);
        Reason refusal = asked.refusal() != null ? asked.refusal() : refusal(asked, l, now);
        if (refusal == null && asked.reuse()) {
            return Optional.empty();
        }
        if (refusal == null) {
            lookups.renew(order.tenantId(), read.lookupId(), asked.newReference(), asked.newEnd());
        }
        renewals.save(new Renewal(order.tenantId(), order.paymentId(), read.lookupId(), submitKey, refusal == null ? null : refusal.name(),
                read.hubLookupId(), asked.newReference(), read.expiresAt(), asked.newEnd(), now));
        return Optional.ofNullable(refusal);
    }

    private static Reason refusal(Asked asked, ProxyLookup l, Instant now) {
        // An earlier renewal left its own reference in the lookup, so for a repeat the two are the same.
        if (l == null || !l.equals(asked.read())
                || asked.reuse() && !(asked.newReference().equals(l.hubLookupId()) && asked.newEnd().equals(l.expiresAt()))) {
            return Reason.CHECK_CHANGED;
        }
        if (!now.isBefore(asked.newEnd())) {
            return asked.reuse() ? Reason.RENEWAL_ENDED : Reason.NEW_CHECK_ENDED;
        }
        return null;
    }

    /** After the claim committed: the log line and the metric. No name, number or reference is written. */
    void report(PaymentOrderV2 order, Asked asked, Reason refusal) {
        if (refusal != null) {
            LOG.warn("tenant {}, payment {}: the name check was not renewed ({}); nothing was sent", order.tenantId(), order.paymentId(), refusal);
        } else if (asked.reuse()) {
            return;
        }
        observer.settled(refusal);
    }
}
