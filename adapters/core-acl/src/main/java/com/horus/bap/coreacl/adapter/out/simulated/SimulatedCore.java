package com.horus.bap.coreacl.adapter.out.simulated;

import com.horus.bap.commons.money.Money;
import com.horus.bap.commons.web.ProblemException;
import com.horus.bap.coreacl.application.port.in.CoreSimulatorControl;
import com.horus.bap.coreacl.application.port.out.CoreBackend;
import com.horus.bap.coreacl.domain.model.CoreAccount;
import com.horus.bap.coreacl.domain.model.CoreCapabilities;
import com.horus.bap.coreacl.domain.model.Hold;
import com.horus.bap.coreacl.domain.model.HoldStatus;
import com.horus.bap.coreacl.domain.model.PlaceHold;
import java.time.Clock;
import java.time.Instant;
import java.time.LocalDate;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import java.util.concurrent.ConcurrentHashMap;

/**
 * The {@code simulated} backend of {@code core-acl}: a core in memory, one per tenant, seeded with the demo accounts.
 * Available balance is the ledger balance less active holds. The simulated hub, when linked (#348), reads that balance
 * and books settled payments and returns through the control API, never through a shared database. A restart is a reset
 * of the test bank.
 */
public final class SimulatedCore implements CoreBackend, CoreSimulatorControl {

    private static final Set<String> BLOCKS_DEBIT = Set.of("DEBIT_BLOCKED", "DIGITAL_DEBIT_BLOCKED");
    private static final Set<String> STATUSES = Set.of("ACTIVE", "DORMANT", "RESTRICTED", "CLOSED");
    private static final Set<String> RESTRICTIONS = Set.of("DEBIT_BLOCKED", "CREDIT_BLOCKED", "DIGITAL_DEBIT_BLOCKED", "LIEN_PRESENT");

    private final SimulatedCoreProperties props;
    private final Clock clock;
    private final Map<String, TenantCore> tenants = new ConcurrentHashMap<>();

    public SimulatedCore(SimulatedCoreProperties props, Clock clock) {
        this.props = props;
        this.clock = clock;
    }

    private TenantCore core(String tenantId) {
        return tenants.computeIfAbsent(tenantId, t -> new TenantCore(props));
    }

    // ---- CoreBackend --------------------------------------------------------------------------------------------------

    @Override
    public CoreCapabilities capabilities(String tenantId) {
        TenantCore c = core(tenantId);
        synchronized (c) {
            return new CoreCapabilities(c.nativeIdempotency, true);
        }
    }

    @Override
    public Optional<CoreAccount> account(String tenantId, String accountId) {
        TenantCore c = core(tenantId);
        synchronized (c) {
            c.check();
            Acc a = c.accounts.get(accountId);
            if (a == null) {
                return Optional.empty();
            }
            Instant now = clock.instant();
            return Optional.of(new CoreAccount(a.id, a.customerId, a.productCode, a.currency, a.status, List.copyOf(a.restrictions),
                    Money.ofMinor(a.currency, a.balanceMinor), Money.ofMinor(a.currency, c.available(a, now)), businessDate(), a.holderName));
        }
    }

    @Override
    public PlaceOutcome place(String tenantId, String key, PlaceHold request) {
        TenantCore c = core(tenantId);
        synchronized (c) {
            c.check();
            String timeout = c.nextPlaceTimeout;
            c.nextPlaceTimeout = null;
            if ("BEFORE_APPLY".equals(timeout)) {
                throw new CoreTimeout("simulated: the core did not answer and placed nothing");
            }
            if (c.nativeIdempotency && c.byKey.containsKey(key)) {
                return new Placed(c.holds.get(c.byKey.get(key)));
            }
            Acc a = c.accounts.get(request.accountId());
            if (a == null) {
                return new AccountUnknown();
            }
            if (!"ACTIVE".equals(a.status) || a.restrictions.stream().anyMatch(BLOCKS_DEBIT::contains)) {
                return new Refused("CORE_ACCOUNT_RESTRICTED", "The account is " + a.status + " " + a.restrictions + ".");
            }
            if (!a.currency.equals(request.amount().currency().getCurrencyCode())) {
                return new Refused("CORE_CURRENCY_MISMATCH", "The account is in " + a.currency + ".");
            }
            Instant now = clock.instant();
            long amount = request.amount().minorUnits();
            if (c.available(a, now) < amount) {
                return new Refused("CORE_INSUFFICIENT_FUNDS", "The available balance is lower than the amount.");
            }
            String holdId = "HLD-" + String.format(Locale.ROOT, "%06d", ++c.holdSequence);
            Hold hold = new Hold(holdId, a.id, request.amount(), request.reference(), key, HoldStatus.ACTIVE, now,
                    request.expiresAt(), null);
            c.holds.put(holdId, hold);
            c.byKey.put(key, holdId);
            if ("AFTER_APPLY".equals(timeout)) {
                throw new CoreTimeout("simulated: the core placed " + holdId + " but the answer was lost");
            }
            return new Placed(hold);
        }
    }

    @Override
    public List<Hold> findHolds(String tenantId, String reference, int limit) {
        TenantCore c = core(tenantId);
        synchronized (c) {
            c.check();
            Instant now = clock.instant();
            return c.holds.values().stream()
                    .filter(h -> h.reference().equals(reference))
                    .map(h -> c.current(h, now))
                    .sorted(Comparator.comparing(Hold::placedAt).thenComparing(Hold::holdId).reversed())
                    .limit(limit)
                    .toList();
        }
    }

    @Override
    public ReleaseOutcome release(String tenantId, String holdId) {
        TenantCore c = core(tenantId);
        synchronized (c) {
            c.check();
            Hold h = c.holds.get(holdId);
            if (h == null) {
                return new HoldUnknown();
            }
            h = c.current(h, clock.instant());
            return switch (h.status()) {
                case RELEASED -> new Released(h, true);
                case CONSUMED, EXPIRED -> new NotReleasable(h);
                case ACTIVE -> {
                    Hold released = h.released(clock.instant());
                    c.holds.put(holdId, released);
                    yield new Released(released, false);
                }
            };
        }
    }

    private LocalDate businessDate() {
        return props.businessDate() != null ? props.businessDate() : LocalDate.ofInstant(clock.instant(), props.zone());
    }

    // ---- CoreSimulatorControl -------------------------------------------------------------------------------------------

    @Override
    public void mode(String tenantId, Boolean available, Boolean nativeIdempotency) {
        TenantCore c = core(tenantId);
        synchronized (c) {
            if (available != null) {
                c.available = available;
            }
            if (nativeIdempotency != null) {
                c.nativeIdempotency = nativeIdempotency;
            }
        }
    }

    @Override
    public void nextPlaceTimesOut(String tenantId, String when) {
        if (!Set.of("BEFORE_APPLY", "AFTER_APPLY").contains(when)) {
            throw ProblemException.validation("when", "must be BEFORE_APPLY or AFTER_APPLY");
        }
        TenantCore c = core(tenantId);
        synchronized (c) {
            c.nextPlaceTimeout = when;
        }
    }

    @Override
    public void consume(String tenantId, String holdId) {
        TenantCore c = core(tenantId);
        synchronized (c) {
            Hold h = c.holds.get(holdId);
            if (h == null) {
                throw ProblemException.notFound("CORE_HOLD_NOT_FOUND", "No hold " + holdId + ".");
            }
            if (c.current(h, clock.instant()).status() != HoldStatus.ACTIVE) {
                throw ProblemException.conflict("CORE_HOLD_STATE_CONFLICT", "Only an active hold can be consumed.");
            }
            Acc a = c.accounts.get(h.accountId());
            a.balanceMinor -= h.amount().minorUnits(); // the core's debit takes the earmarked money
            c.holds.put(holdId, h.withStatus(HoldStatus.CONSUMED));
        }
    }

    @Override
    public void account(String tenantId, String accountId, String status, List<String> restrictions, Long balanceMinor) {
        if (status != null && !STATUSES.contains(status)) {
            throw ProblemException.validation("status", "must be one of " + STATUSES);
        }
        if (restrictions != null && !RESTRICTIONS.containsAll(restrictions)) {
            throw ProblemException.validation("restrictions", "must be among " + RESTRICTIONS);
        }
        TenantCore c = core(tenantId);
        synchronized (c) {
            Acc a = c.accounts.get(accountId);
            if (a == null) {
                throw ProblemException.notFound("CORE_ACCOUNT_NOT_FOUND", "No core account " + accountId + ".");
            }
            if (status != null) {
                a.status = status;
            }
            if (restrictions != null) {
                a.restrictions = List.copyOf(restrictions);
            }
            if (balanceMinor != null) {
                a.balanceMinor = balanceMinor;
            }
        }
    }

    @Override
    public CoreAccount view(String tenantId, String accountId) {
        TenantCore c = core(tenantId);
        synchronized (c) {
            Acc a = c.accounts.get(accountId);
            if (a == null) {
                throw ProblemException.notFound("CORE_ACCOUNT_NOT_FOUND", "No core account " + accountId + ".");
            }
            return new CoreAccount(a.id, a.customerId, a.productCode, a.currency, a.status, List.copyOf(a.restrictions), Money.ofMinor(a.currency, a.balanceMinor),
                    Money.ofMinor(a.currency, c.available(a, clock.instant())), businessDate(), a.holderName);
        }
    }

    @Override
    public Booking book(String tenantId, String accountId, BookingRequest request) {
        if (request.reference() == null || request.reference().isBlank() || request.reference().length() > 64) {
            throw ProblemException.validation("reference", "must be 1 to 64 characters");
        }
        if (!Set.of("DEBIT", "CREDIT").contains(request.direction())) {
            throw ProblemException.validation("direction", "must be DEBIT or CREDIT");
        }
        if (request.amount() == null || request.amount().minorUnits() <= 0) {
            throw ProblemException.validation("amount", "must be greater than zero");
        }
        if (request.holdId() != null && !"DEBIT".equals(request.direction())) {
            throw ProblemException.validation("holdId", "only a debit consumes a hold");
        }
        TenantCore c = core(tenantId);
        synchronized (c) {
            Acc a = c.accounts.get(accountId);
            if (a == null) {
                throw ProblemException.notFound("CORE_ACCOUNT_NOT_FOUND", "No core account " + accountId + ".");
            }
            Instant now = clock.instant();
            BookingRequest stored = c.bookings.get(request.reference());
            if (stored != null) {
                if (!stored.equals(request) || !accountId.equals(c.bookedOn.get(request.reference()))) {
                    throw ProblemException.conflict("CORE_BOOKING_REFERENCE_CONFLICT",
                            "Reference " + request.reference() + " was booked with another body.");
                }
                return booking(c, a, request, true, now);
            }
            if (!a.currency.equals(request.amount().currency().getCurrencyCode())) {
                throw ProblemException.unprocessable("CORE_CURRENCY_MISMATCH", "Currency mismatch", "The account is in " + a.currency + ".");
            }
            long minor = request.amount().minorUnits();
            if ("DEBIT".equals(request.direction())) {
                Hold h = request.holdId() == null ? null : c.holds.get(request.holdId());
                if (h != null && h.accountId().equals(a.id) && c.current(h, now).status() == HoldStatus.ACTIVE) {
                    c.holds.put(h.holdId(), h.withStatus(HoldStatus.CONSUMED)); // the debit takes the earmarked money
                }
                a.balanceMinor -= minor;
            } else {
                a.balanceMinor += minor;
            }
            c.bookings.put(request.reference(), request);
            c.bookedOn.put(request.reference(), accountId);
            return booking(c, a, request, false, now);
        }
    }

    private static Booking booking(TenantCore c, Acc a, BookingRequest r, boolean replayed, Instant now) {
        return new Booking(r.reference(), a.id, r.direction(), r.amount(), r.holdId(), replayed, Money.ofMinor(a.currency, a.balanceMinor),
                Money.ofMinor(a.currency, c.available(a, now)));
    }

    @Override
    public String describe(String tenantId) {
        TenantCore c = core(tenantId);
        synchronized (c) {
            return "available=" + c.available + " nativeIdempotency=" + c.nativeIdempotency + " nextPlaceTimeout="
                    + (c.nextPlaceTimeout == null ? "none" : c.nextPlaceTimeout) + " holds=" + c.holds.size() + " bookings=" + c.bookings.size();
        }
    }

    @Override
    public void reset(String tenantId) {
        tenants.remove(tenantId);
    }

    // ---- state ------------------------------------------------------------------------------------------------------------

    private static final class Acc {
        final String id;
        final String customerId;
        final String productCode;
        final String holderName;
        final String currency;
        String status;
        List<String> restrictions;
        long balanceMinor;

        Acc(SimulatedCoreProperties.Account seed) {
            this.id = seed.id();
            this.customerId = seed.customerId();
            this.productCode = seed.productCode();
            this.holderName = seed.holderName();
            this.currency = seed.currency();
            this.status = seed.status();
            this.restrictions = new ArrayList<>(seed.restrictions());
            this.balanceMinor = seed.balanceMinor();
        }
    }

    private static final class TenantCore {
        final Map<String, Acc> accounts = new LinkedHashMap<>();
        final Map<String, Hold> holds = new LinkedHashMap<>();
        final Map<String, String> byKey = new HashMap<>();
        final Map<String, BookingRequest> bookings = new HashMap<>();
        final Map<String, String> bookedOn = new HashMap<>();
        boolean available = true;
        boolean nativeIdempotency;
        String nextPlaceTimeout;
        long holdSequence;

        TenantCore(SimulatedCoreProperties props) {
            props.accounts().forEach(a -> accounts.put(a.id(), new Acc(a)));
            nativeIdempotency = props.nativeIdempotency();
        }

        void check() {
            if (!available) {
                throw new CoreUnavailable("simulated: the core is down");
            }
        }

        /** The hold as of {@code now}: an active hold past its expiry is expired. */
        Hold current(Hold h, Instant now) {
            return h.status() == HoldStatus.ACTIVE && !h.earmarksAt(now) ? h.withStatus(HoldStatus.EXPIRED) : h;
        }

        long available(Acc a, Instant now) {
            long held = holds.values().stream()
                    .filter(h -> h.accountId().equals(a.id) && h.earmarksAt(now))
                    .mapToLong(h -> h.amount().minorUnits())
                    .sum();
            return a.balanceMinor - held;
        }
    }
}
