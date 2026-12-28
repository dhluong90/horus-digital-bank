package com.horus.bap.payments.application.service;

import com.horus.bap.commons.money.Money;
import com.horus.bap.payments.application.port.in.LimitUseCase;
import com.horus.bap.payments.application.port.out.EventPublisher;
import com.horus.bap.payments.application.port.out.BankLimitStore;
import com.horus.bap.payments.application.port.out.CustomerLimitStore;
import com.horus.bap.payments.application.port.out.LimitStore;
import com.horus.bap.payments.domain.model.AppliedLimits;
import com.horus.bap.payments.domain.model.BankLimitCap;
import com.horus.bap.payments.domain.model.CustomerLimit;
import com.horus.bap.payments.domain.model.LimitCounter;
import com.horus.bap.payments.domain.model.LimitReservation;
import com.horus.bap.payments.domain.model.ReservationStatus;
import java.time.Clock;
import java.time.Instant;
import java.time.LocalDate;
import java.time.ZoneId;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.function.Supplier;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

/** Atomic daily limit counter reservation and idempotent release by key (W22). */
public class LimitService implements LimitUseCase, OrderLimits {

    private static final Logger LOG = LoggerFactory.getLogger(LimitService.class);

    private final LimitStore store;
    private final BankLimitStore bankCaps;
    private final CustomerLimitStore customerLimits;
    private final EventPublisher events;
    private final Clock clock;
    private final ZoneId businessZone;
    private final Supplier<String> ids;
    private final LimitChannels channels;
    private final LimitTypes types;

    public LimitService(LimitStore store, BankLimitStore bankCaps, CustomerLimitStore customerLimits, EventPublisher events, Clock clock,
                        ZoneId businessZone, Supplier<String> ids, LimitChannels channels, LimitTypes types) {
        this.types = types;
        this.customerLimits = customerLimits;
        this.channels = channels;
        this.store = store;
        this.bankCaps = bankCaps;
        this.events = events;
        this.clock = clock;
        this.businessZone = businessZone;
        this.ids = ids;
    }

    @Override
    public ReservationView reserve(Reserve c) {
        Instant now = clock.instant();
        String limitType = countsUnder(c);
        String channel = c.channel() == null || c.channel().isBlank() ? null : channels.requireKnown(c.channel());
        LocalDate businessDate = c.businessDate() != null ? c.businessDate() : now.atZone(businessZone).toLocalDate();
        String currency = c.amount().currency().getCurrencyCode();
        if (!c.amount().currency().equals(c.limit().currency())) {
            throw new IllegalArgumentException("amount and limit currencies must match");
        }
        if (!c.expiresAt().isAfter(now)) {
            throw new IllegalArgumentException("expiresAt must be in the future");
        }

        store.ensureCounter(c.tenantId(), c.partyId(), limitType, businessDate, currency, now);
        LimitCounter counter = store.findCounterForUpdate(c.tenantId(), c.partyId(), limitType, businessDate, currency)
            .orElseThrow(() -> new IllegalStateException("Limit counter missing after ensure"));

        counter = expireForCounter(counter, now, c.correlationId());
        // The bank's approved caps and the customer's own limit (#300) can only lower what the rule set allows; the next payment sees them.
        AppliedLimits limits = appliedLimits(c.tenantId(), c.partyId(), limitType, channel, currency);
        Money dailyLimit = limits.daily(c.limit());
        Money left = counter.left(dailyLimit);
        Money perPayment = limits.bankPerPayment();
        // When both refuse, the one that leaves the customer less is named; at the same amount it is the one that also holds tomorrow.
        if (perPayment != null && c.amount().compareTo(perPayment) > 0 && perPayment.compareTo(left) <= 0) {
            throw new LimitExceeded(LimitExceeded.Kind.PER_PAYMENT_LIMIT_EXCEEDED, "This payment is over the " + display(perPayment)
                + " limit for a single payment of this type.");
        }
        if (!counter.canReserve(c.amount(), dailyLimit)) {
            throw new LimitExceeded(LimitExceeded.Kind.DAILY_LIMIT_EXCEEDED, "This payment is over your daily limit of "
                + display(dailyLimit) + " for this type of payment. You have " + display(left) + " left today.");
        }

        LimitCounter updated = counter.add(c.amount(), now);
        store.updateCounter(updated);

        String reservationId = "lim_" + ids.get();
        LimitReservation reservation = new LimitReservation(
            c.tenantId(),
            reservationId,
            c.reservationKey(),
            c.paymentId(),
            c.partyId(),
            limitType,
            businessDate,
            c.amount(),
            c.limit(),
            ReservationStatus.RESERVED,
            c.expiresAt(),
            clock.instant(), // under the lock of the counter: the reservations of a day are counted in this order
            null,
            null
        );
        store.insertReservation(reservation);
        // The audit can show which channel and which daily limit applied to this reservation.
        Map<String, Object> reserved = eventPayload(reservation, updated.reserved());
        reserved.put("channel", channel == null ? "NONE" : channel);
        reserved.put("appliedDailyLimit", Map.of("currency", dailyLimit.currency().getCurrencyCode(), "amountMinor", dailyLimit.minorUnits()));
        events.limitChanged("payments.limit.reserved.v1", reservation.tenantId(), reservation.reservationId(),
            c.correlationId(), reserved);
        return new ReservationView(reservation, updated.reserved());
    }

    @Override
    public ReleaseResult releaseById(ReleaseById c) {
        Instant now = clock.instant();
        LimitReservation existing = store.findReservationForUpdate(c.tenantId(), c.reservationId())
            .orElseThrow(() -> new LimitReservationNotFound(c.reservationId()));
        return releaseLockedReservation(existing, now, c.correlationId());
    }

    @Override
    public ReleaseResult releaseByKey(ReleaseByKey c) {
        Instant now = clock.instant();
        LimitReservation existing = store.findReservationByKeyForUpdate(c.tenantId(), c.reservationKey()).orElse(null);
        if (existing == null) {
            return new ReleaseResult(c.reservationKey(), null, "NOOP", null);
        }
        return releaseLockedReservation(existing, now, c.correlationId());
    }

    @Override
    public ReservationView getReservation(String tenantId, String reservationId) {
        LimitReservation res = store.findReservation(tenantId, reservationId)
            .orElseThrow(() -> new LimitReservationNotFound(reservationId));
        Money total = store.findCounter(
                tenantId, res.partyId(), res.limitType(), res.businessDate(), res.amount().currency().getCurrencyCode())
            .map(LimitCounter::reserved)
            .orElse(Money.zero(res.amount().currency().getCurrencyCode()));
        return new ReservationView(res, total);
    }

    @Override
    public LimitCounter getCounter(String tenantId, String partyId, String type, LocalDate businessDate, String currency) {
        String limitType = types.canonical(type);
        Instant now = clock.instant();
        LocalDate day = businessDate != null ? businessDate : now.atZone(businessZone).toLocalDate();
        return store.findCounter(tenantId, partyId, limitType, day, currency)
            .orElseGet(() -> new LimitCounter(tenantId, partyId, limitType, day, Money.zero(currency), now));
    }

    @Override
    public AppliedLimits getAppliedLimits(String tenantId, String partyId, String type, String channel, String currency) {
        return appliedLimits(tenantId, partyId, types.canonical(type), channel == null || channel.isBlank() ? null : channels.requireKnown(channel), currency);
    }

    @Override
    public SendLimits checkBeforeSending(String tenantId, String paymentId, String partyId, String reservationId, String channel) {
        LimitReservation own = requireOwn(tenantId, reservationId, paymentId, partyId);
        if (!own.isCounted()) {
            throw new LimitReservationLapsed(reservationId, own.status().name());
        }
        AppliedLimits now = getAppliedLimits(tenantId, partyId, own.limitType(), channel, own.amount().currency().getCurrencyCode());
        Money counted = store.countedUpTo(own);
        Money daily = now.daily(counted); // lower than what is counted only when a cap or the customer's limit is
        Refusal refusal = now.bankPerPayment() != null && own.amount().compareTo(now.bankPerPayment()) > 0 ? Refusal.PER_PAYMENT_LIMIT_EXCEEDED
            : daily.compareTo(counted) < 0 ? Refusal.LIMIT_EXCEEDED : null;
        return new SendLimits(refusal, counted);
    }

    private LimitReservation requireOwn(String tenantId, String reservationId, String paymentId, String partyId) {
        return store.findReservation(tenantId, reservationId).filter(r -> r.belongsTo(paymentId, partyId))
            .orElseThrow(() -> new LimitReservationLapsed(reservationId, "not one of this payment"));
    }

    /**
     * The limit a payment counts under: what the rule set says, unless the order's type is another name of one limit. Then it is that limit
     * (#641): a rule set of an earlier release, still published after an update, must not lead bills past the Bills limit.
     */
    private String countsUnder(Reserve c) {
        String ruled = types.canonical(c.limitType());
        String own = c.paymentId() == null ? null : store.findPaymentType(c.tenantId(), c.paymentId()).flatMap(types::aliasOf).orElse(null);
        if (own == null || own.equals(ruled)) {
            return ruled;
        }
        LOG.warn("order {} counts under {}, not {} as its limit rule says; publish the pay-limits rule set of this release", c.paymentId(), own, ruled);
        return own;
    }

    /**
     * Every name of the type counts and the strictest wins (#641). Without a channel every cap of the type applies. A raise of the
     * customer's limit still waiting does not count.
     */
    private AppliedLimits appliedLimits(String tenantId, String partyId, String limitType, String channel, String currency) {
        List<BankLimitCap> caps = bankCaps.findApplicableCaps(tenantId, types.names(limitType), channel);
        List<Money> own = types.names(limitType).stream().flatMap(n -> customerLimits.find(tenantId, partyId, n).stream())
            .map(CustomerLimit::effective).toList();
        for (BankLimitCap cap : caps) {
            requireCurrency("the bank cap for " + limitType, cap.dailyLimit(), currency);
        }
        own.forEach(limit -> requireCurrency("the customer limit for " + limitType, limit, currency));
        return AppliedLimits.of(caps, own.stream().min(Money::compareTo).orElse(null));
    }

    private static void requireCurrency(String what, Money limit, String currency) {
        if (!limit.currency().getCurrencyCode().equals(currency)) {
            throw new IllegalArgumentException(what + " is in " + limit.currency() + ", not " + currency);
        }
    }

    protected ReleaseResult releaseLockedReservation(LimitReservation existing, Instant now, String correlationId) {
        String currency = existing.amount().currency().getCurrencyCode();
        store.ensureCounter(existing.tenantId(), existing.partyId(), existing.limitType(), existing.businessDate(), currency, now);
        LimitCounter counter = store.findCounterForUpdate(
                existing.tenantId(), existing.partyId(), existing.limitType(), existing.businessDate(), currency)
            .orElseThrow();

        if (existing.status() != ReservationStatus.RESERVED) {
            return new ReleaseResult(existing.reservationKey(), existing.reservationId(),
                existing.status().name(), counter.reserved());
        }
        LimitReservation next = existing.isExpiredAt(now) ? existing.expire(now) : existing.release(now);
        LimitCounter updated = counter.subtract(existing.amount(), now);
        store.updateReservation(next);
        store.updateCounter(updated);
        String eventType = next.status() == ReservationStatus.EXPIRED
            ? "payments.limit.expired.v1"
            : "payments.limit.released.v1";
        events.limitChanged(eventType, next.tenantId(), next.reservationId(), correlationId,
            eventPayload(next, updated.reserved()));
        return new ReleaseResult(next.reservationKey(), next.reservationId(), next.status().name(), updated.reserved());
    }

    /**
     * Expires one reservation that is past its expiry by the database clock and not pinned, and gives its amount back to the
     * counter. Locks the counter first and the reservation second, like {@link #reserve}. Run it inside a transaction.
     *
     * @return true when this call expired it; false when it was already settled, pinned, released or not yet due
     */
    public boolean expireDue(String tenantId, String reservationId, String correlationId) {
        Instant now = clock.instant();
        LimitReservation seen = store.findReservation(tenantId, reservationId).orElse(null);
        if (seen == null) {
            return false;
        }
        String currency = seen.amount().currency().getCurrencyCode();
        store.ensureCounter(tenantId, seen.partyId(), seen.limitType(), seen.businessDate(), currency, now);
        LimitCounter counter = store.findCounterForUpdate(tenantId, seen.partyId(), seen.limitType(), seen.businessDate(), currency)
            .orElseThrow();
        LimitReservation due = store.findDueForUpdate(tenantId, reservationId).orElse(null);
        if (due == null) {
            return false;
        }
        LimitReservation marked = due.expire(now);
        LimitCounter updated = counter.subtract(due.amount(), now);
        store.updateReservation(marked);
        store.updateCounter(updated);
        events.limitChanged("payments.limit.expired.v1", marked.tenantId(), marked.reservationId(), correlationId,
            eventPayload(marked, updated.reserved()));
        return true;
    }

    // ---- the order's outcome ends the reservation (B1 of #282), in the transaction of the order's state change ---------

    @Override
    public void pinWhileWaiting(String tenantId, String reservationId, String paymentId, String partyId) {
        requireOwn(tenantId, reservationId, paymentId, partyId);
        pinForSubmission(tenantId, reservationId, paymentId);
    }

    @Override
    public void pinForSubmission(String tenantId, String reservationId, String paymentId) {
        Instant now = clock.instant();
        Optional<Locked> locked = lockForOrder(tenantId, reservationId, paymentId, now);
        if (locked.isEmpty()) {
            return;
        }
        LimitReservation res = locked.get().reservation();
        if (res.namesAnother(paymentId)) {
            throw new LimitReservationLapsed(reservationId, "not one of this payment");
        }
        if (res.status() != ReservationStatus.RESERVED) {
            throw new LimitReservationLapsed(reservationId, res.status().name());
        }
        if (!res.isPinned()) {
            store.updateReservation(res.pin(now));
        }
    }

    @Override
    public void consumeOnSettlement(String tenantId, String reservationId, String paymentId, String correlationId) {
        Instant now = clock.instant();
        Optional<Locked> locked = lockForOrder(tenantId, reservationId, paymentId, now);
        if (locked.isEmpty()) {
            return;
        }
        LimitReservation res = locked.get().reservation();
        if (isOfAnother(res, paymentId) || res.status() == ReservationStatus.CONSUMED) {
            return;
        }
        if (!res.isCounted()) {
            // The money left although the reservation had lapsed: count it again, the counter must show what was paid.
            LOG.warn("limit reservation {} of settled order {} was {}; counting it again", reservationId, paymentId, res.status());
            store.updateCounter(locked.get().counter().add(res.amount(), now));
        }
        store.updateReservation(res.consume(now));
    }

    @Override
    public void releaseOnFailure(String tenantId, String reservationId, String paymentId, String correlationId) {
        Instant now = clock.instant();
        lockForOrder(tenantId, reservationId, paymentId, now).ifPresent(l -> {
            if (!isOfAnother(l.reservation(), paymentId) && l.reservation().status() == ReservationStatus.RESERVED) {
                releaseLockedReservation(l.reservation(), now, correlationId);
            }
        });
    }

    /** The end of an order must not stop on this, but it never touches what was reserved for another payment. */
    private static boolean isOfAnother(LimitReservation reservation, String paymentId) {
        boolean another = reservation.namesAnother(paymentId);
        if (another) {
            LOG.warn("order {} names limit reservation {}, which belongs to another payment; it is left alone", paymentId, reservation.reservationId());
        }
        return another;
    }

    private record Locked(LimitReservation reservation, LimitCounter counter) {
    }

    /** Locks the counter first and the reservation second, the order {@link #reserve} uses, so the two cannot deadlock. */
    private Optional<Locked> lockForOrder(String tenantId, String reservationId, String paymentId, Instant now) {
        if (reservationId == null) {
            return Optional.empty();
        }
        LimitReservation seen = store.findReservation(tenantId, reservationId).orElse(null);
        if (seen == null) {
            LOG.warn("order {} names limit reservation {}, which this service does not hold", paymentId, reservationId);
            return Optional.empty();
        }
        String currency = seen.amount().currency().getCurrencyCode();
        store.ensureCounter(tenantId, seen.partyId(), seen.limitType(), seen.businessDate(), currency, now);
        LimitCounter counter = store.findCounterForUpdate(tenantId, seen.partyId(), seen.limitType(), seen.businessDate(), currency)
            .orElseThrow();
        LimitReservation res = store.findReservationForUpdate(tenantId, reservationId).orElseThrow();
        return Optional.of(new Locked(res, counter));
    }

    private LimitCounter expireForCounter(LimitCounter counter, Instant now, String correlationId) {
        String currency = counter.reserved().currency().getCurrencyCode();
        List<LimitReservation> expired = store.findExpiredForCounterForUpdate(
            counter.tenantId(), counter.partyId(), counter.limitType(), counter.businessDate(), currency, now);
        LimitCounter current = counter;
        for (LimitReservation res : expired) {
            if (!res.isExpiredAt(now)) {
                continue;
            }
            LimitReservation marked = res.expire(now);
            current = current.subtract(res.amount(), now);
            store.updateReservation(marked);
            events.limitChanged("payments.limit.expired.v1", marked.tenantId(), marked.reservationId(),
                correlationId, eventPayload(marked, current.reserved()));
        }
        if (!expired.isEmpty()) {
            store.updateCounter(current);
        }
        return current;
    }

    private static String display(Money m) {
        return String.format(java.util.Locale.ROOT, "%s %,.2f", m.currency().getCurrencyCode(), m.amount());
    }

    private static Map<String, Object> eventPayload(LimitReservation r, Money reservedTotal) {
        Map<String, Object> data = new LinkedHashMap<>();
        data.put("reservationId", r.reservationId());
        data.put("reservationKey", r.reservationKey());
        if (r.paymentId() != null) {
            data.put("paymentId", r.paymentId());
        }
        data.put("partyId", r.partyId());
        data.put("limitType", r.limitType());
        data.put("businessDate", r.businessDate().toString());
        data.put("status", r.status().name());
        data.put("amount", Map.of("currency", r.amount().currency().getCurrencyCode(), "amountMinor", r.amount().minorUnits()));
        data.put("limit", Map.of("currency", r.limit().currency().getCurrencyCode(), "amountMinor", r.limit().minorUnits()));
        data.put("reservedTotal", Map.of("currency", reservedTotal.currency().getCurrencyCode(), "amountMinor", reservedTotal.minorUnits()));
        data.put("expiresAt", r.expiresAt().toString());
        return data;
    }
}
