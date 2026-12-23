package com.horus.bap.payments.application.service;

import com.horus.bap.commons.web.ProblemException;
import com.horus.bap.payments.application.port.in.OrderV2UseCase;
import com.horus.bap.payments.application.port.in.OverseasTrackingUseCase;
import com.horus.bap.payments.application.port.out.EventPublisher;
import com.horus.bap.payments.application.port.out.OrderV2Store;
import com.horus.bap.payments.application.port.out.TrackingStore;
import com.horus.bap.payments.application.port.out.Transactions;
import com.horus.bap.payments.domain.model.v2.BusinessCalendar;
import com.horus.bap.payments.domain.model.v2.OrderStateV2;
import com.horus.bap.payments.domain.model.v2.PaymentOrderV2;
import com.horus.bap.payments.domain.model.v2.TrackingStep;
import java.time.Clock;
import java.time.Instant;
import java.time.ZoneId;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

/**
 * Tracking of overseas payments (M6, #336). A step is recorded once (the inbox keeps the hub's event id), only moves forward, and never
 * changes the order's status: the hub's status events do that. A payment that is still on its way past its resolution deadline goes to
 * repair (UNKNOWN); the customer is told "we are looking into it" and never the word repair.
 */
public class OverseasTrackingService implements OverseasTrackingUseCase {

    private static final Logger LOG = LoggerFactory.getLogger(OverseasTrackingService.class);
    private static final String TRACKED = "payments.order.tracked.v1";
    private static final Set<String> KNOWN = Set.of("SENT", "IN_PROGRESS", "AT_INTERMEDIARY", "CREDITED");

    private final OverseasPolicy policy;
    private final OrderV2Store orders;
    private final TrackingStore tracking;
    private final OrderV2UseCase orderUseCase;
    private final EventPublisher events;
    private final Transactions tx;
    private final Clock clock;
    private final ZoneId zone;
    private final BusinessCalendar calendar;

    public OverseasTrackingService(OverseasPolicy policy, OrderV2Store orders, TrackingStore tracking, OrderV2UseCase orderUseCase,
                                   EventPublisher events, Transactions tx, Clock clock, ZoneId zone,
                                   BusinessCalendar calendar) {
        this.policy = policy;
        this.orders = orders;
        this.tracking = tracking;
        this.orderUseCase = orderUseCase;
        this.events = events;
        this.tx = tx;
        this.clock = clock;
        this.zone = zone;
        this.calendar = calendar;
    }

    @Override
    public boolean onStep(String tenantId, String eventId, String paymentId, TrackingStep raw, String correlationId) {
        // An unknown word shows as "in progress" and keeps the hub's place on the ladder, clamped; the raw word is never stored.
        String word = KNOWN.contains(raw.step()) ? raw.step() : "IN_PROGRESS";
        int sequence = Math.max(1, Math.min(4, raw.sequence()));
        boolean neutral = "IN_PROGRESS".equals(word);
        TrackingStep step = new TrackingStep(word, sequence, neutral ? null : raw.agentBic(), neutral ? null : raw.agentName(),
                raw.trackedAt() == null ? clock.instant() : raw.trackedAt(), raw.hubMessageId());
        return tx.inTransaction(() -> {
            if (!orders.firstSeenHubEvent(tenantId, eventId, "payment-hub.payment.tracked.v1", paymentId)) {
                return false;
            }
            var found = orders.findForUpdate(tenantId, paymentId);
            if (found.isEmpty() || !"OVERSEAS".equals(found.get().creditorKind())) {
                LOG.warn("tracking event {} for an unknown or not overseas order {} kept in the inbox only", eventId, paymentId);
                return false;
            }
            if (!tracking.record(tenantId, paymentId, step)) {
                return false;
            }
            Map<String, Object> data = new LinkedHashMap<>();
            data.put("paymentId", paymentId);
            data.put("partyId", found.get().partyId());
            data.put("step", step.step());
            data.put("sequence", step.sequence());
            data.put("trackedAt", step.trackedAt().toString());
            if (step.agentName() != null) {
                data.put("agentName", step.agentName());
            }
            events.controlChanged(TRACKED, tenantId, paymentId, correlationId, data);
            return true;
        });
    }

    @Override
    public Tracking read(String tenantId, String partyId, String paymentId) {
        PaymentOrderV2 o = orders.find(tenantId, paymentId)
                .filter(x -> x.partyId().equals(partyId) && "OVERSEAS".equals(x.creditorKind()))
                .orElseThrow(() -> ProblemException.notFound("PAYMENT_NOT_FOUND", "Payment order " + paymentId + " not found."));
        List<Entry> entries = new ArrayList<>();
        for (TrackingStep s : tracking.steps(tenantId, paymentId)) {
            OverseasPolicy.Wording w = policy.wordingFor(s.step());
            entries.add(new Entry(s.step(), s.sequence(), w.title(), w.line(), s.agentName(), s.trackedAt()));
        }
        boolean late = o.status() == OrderStateV2.UNKNOWN || pastDeadline(o, clock.instant());
        OverseasPolicy.Wording notice = late ? policy.wording().get("LATE") : null;
        // A payment in repair reads as sent: the customer never sees the word UNKNOWN or repair.
        String shown = o.status() == OrderStateV2.UNKNOWN ? OrderStateV2.SENT.name() : o.status().name();
        return new Tracking(paymentId, shown, entries, late, notice == null ? null : new Wording(notice.title(), notice.line()));
    }

    private boolean pastDeadline(PaymentOrderV2 o, Instant now) {
        if (o.submission() == null || o.submission().submittedAt() == null
                || o.status() != OrderStateV2.ROUTED && o.status() != OrderStateV2.SENT) {
            return false;
        }
        return dueAt(o).map(due -> due.isBefore(now)).orElse(false);
    }

    /** When the payment goes to repair: elapsed time, or working days of the bank's calendar, as the service level says. */
    private Optional<Instant> dueAt(PaymentOrderV2 o) {
        return policy.dueAt(o.submission().serviceLevel(), o.submission().submittedAt(), zone, calendar);
    }

    @Override
    public int sweepOverdue(int batch) {
        int moved = 0;
        Instant now = clock.instant();
        Set<String> levels = new java.util.LinkedHashSet<>(policy.resolutionDeadline().keySet());
        levels.addAll(policy.resolutionWorkingDays().keySet());
        for (String level : levels) {
            // Working days are never fewer calendar days, so the oldest are read first and the ones not yet due are left.
            for (PaymentOrderV2 o : orders.inflightSentBefore(level, now.minus(policy.shortestWait(level)), batch)) {
                if (dueAt(o).map(due -> due.isAfter(now)).orElse(true)) {
                    continue;
                }
                try {
                    orderUseCase.markStatusUnknown(o.tenantId(), o.paymentId(), "tracking-sweep-" + o.paymentId());
                    moved++;
                } catch (RuntimeException ex) {
                    LOG.warn("overdue order {} not moved to repair: {}", o.paymentId(), ex.toString());
                }
            }
        }
        return moved;
    }
}
