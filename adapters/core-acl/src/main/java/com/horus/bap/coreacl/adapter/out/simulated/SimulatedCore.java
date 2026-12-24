package com.horus.bap.coreacl.adapter.out.simulated;

import com.horus.bap.commons.money.Money;
import com.horus.bap.commons.web.ProblemException;
import com.horus.bap.coreacl.application.port.in.CoreSimulatorControl;
import com.horus.bap.coreacl.application.port.out.CoreBackend;
import com.horus.bap.coreacl.domain.model.CoreAccount;
import com.horus.bap.coreacl.domain.model.CoreBiller;
import com.horus.bap.coreacl.domain.model.CoreBillerFigures;
import com.horus.bap.coreacl.domain.model.CoreCapabilities;
import com.horus.bap.coreacl.domain.model.CoreEntry;
import com.horus.bap.coreacl.domain.model.EntryPage;
import com.horus.bap.coreacl.domain.model.EntryText;
import com.horus.bap.coreacl.domain.model.Hold;
import com.horus.bap.coreacl.domain.model.HoldStatus;
import com.horus.bap.coreacl.domain.model.Lien;
import com.horus.bap.coreacl.domain.model.LienStatus;
import com.horus.bap.coreacl.domain.model.PlaceHold;
import com.horus.bap.coreacl.domain.model.PlaceLien;
import com.horus.bap.coreacl.domain.model.ReleaseRestriction;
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
 * Available balance is the ledger balance less active holds and liens. The simulated hub, when linked (#348), reads that balance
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
            return Optional.of(new CoreAccount(a.id, a.customerId, a.productCode, a.currency, a.status, c.restrictions(a, clock.instant()),
                    Money.ofMinor(a.currency, a.balanceMinor), Money.ofMinor(a.currency, c.available(a, now)), businessDate(), a.holderName, c.activeLiens(a, now)));
        }
    }

    @Override
    public List<CoreBiller> billers(String tenantId) {
        TenantCore c = core(tenantId);
        synchronized (c) {
            c.check();
            return props.billers().stream().map(b -> new CoreBiller(b.code(), b.name(), b.kind(), b.settlementAccountId(),
                    b.settlementBankCode(), b.referenceRegex(), b.referenceCheck())).toList();
        }
    }

    @Override
    public Optional<CoreBillerFigures> billerFigures(String tenantId, String billerCode, String reference) {
        TenantCore c = core(tenantId);
        synchronized (c) {
            c.check();
            return props.billers().stream().filter(b -> b.code().equals(billerCode)).findFirst()
                    .flatMap(b -> b.references().stream().filter(r -> r.reference().equals(reference)).findFirst()
                            .map(r -> new CoreBillerFigures(b.code(), b.kind(), r.customerId(), money(r.currency(), r.statementBalanceMinor()),
                                    money(r.currency(), r.minimumDueMinor()), money(r.currency(), r.instalmentMinor()), r.dueDate())));
        }
    }

    private static Money money(String currency, Long minor) {
        return minor == null ? null : Money.ofMinor(currency, minor);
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

    @Override
    public LienPlaceOutcome placeLien(String tenantId, String key, PlaceLien request) {
        TenantCore c = core(tenantId);
        synchronized (c) {
            c.check();
            Acc a = c.accounts.get(request.accountId());
            if (a == null) {
                return new LienAccountUnknown();
            }
            if (!"ACTIVE".equals(a.status) || a.restrictions.stream().anyMatch(BLOCKS_DEBIT::contains)) {
                return new LienRefused("CORE_ACCOUNT_RESTRICTED", "The account is " + a.status + " " + a.restrictions + ".");
            }
            if (!a.currency.equals(request.amount().currency().getCurrencyCode())) {
                return new LienRefused("CORE_CURRENCY_MISMATCH", "The account is in " + a.currency + ".");
            }
            Instant now = clock.instant();
            if (c.available(a, now) < request.amount().minorUnits()) {
                return new LienRefused("CORE_INSUFFICIENT_FUNDS", "The available balance is lower than the amount.");
            }
            String lienId = "LIN-" + String.format(Locale.ROOT, "%06d", ++c.lienSequence);
            Lien lien = new Lien(lienId, a.id, request.amount(), request.reference(), request.reason(),
                    request.releaseRestriction(), key, LienStatus.ACTIVE, now, request.expiresAt(), null);
            c.liens.put(lienId, lien);
            return new LienPlaced(lien);
        }
    }

    @Override
    public List<Lien> findLiens(String tenantId, String accountId, String reference, int limit) {
        TenantCore c = core(tenantId);
        synchronized (c) {
            c.check();
            Instant now = clock.instant();
            return c.liens.values().stream()
                    .filter(l -> accountId == null || l.accountId().equals(accountId))
                    .filter(l -> reference == null || l.reference().equals(reference))
                    .map(l -> c.current(l, now))
                    .sorted(Comparator.comparing(Lien::placedAt).thenComparing(Lien::lienId).reversed())
                    .limit(limit)
                    .toList();
        }
    }

    @Override
    public Optional<EntryPage> entries(String tenantId, String accountId, LocalDate from, LocalDate to, String reference,
                                       Instant afterPostedAt, String afterEntryId, int limit) {
        TenantCore c = core(tenantId);
        synchronized (c) {
            c.check();
            if (!c.accounts.containsKey(accountId)) {
                return Optional.empty();
            }
            Comparator<Stored> newestFirst = Comparator.comparing((Stored e) -> e.entry().postedAt())
                    .thenComparing(e -> e.entry().entryId()).reversed();
            List<CoreEntry> matches = c.entries.stream()
                    .filter(e -> e.entry().accountId().equals(accountId))
                    .filter(e -> from == null || !e.entry().bookingDate().isBefore(from))
                    .filter(e -> to == null || !e.entry().bookingDate().isAfter(to))
                    .filter(e -> reference == null || reference.equals(e.entry().reference()))
                    .sorted(newestFirst)
                    .filter(e -> afterPostedAt == null || e.entry().postedAt().isBefore(afterPostedAt)
                            || (e.entry().postedAt().equals(afterPostedAt) && e.entry().entryId().compareTo(afterEntryId) < 0))
                    .limit((long) limit + 1)
                    .map(Stored::entry)
                    .toList();
            boolean more = matches.size() > limit;
            return Optional.of(new EntryPage(more ? matches.subList(0, limit) : matches, more, props.earliestEntryDate()));
        }
    }

    @Override
    public LienReleaseOutcome releaseLien(String tenantId, String lienId, ReleaseRestriction satisfied) {
        TenantCore c = core(tenantId);
        synchronized (c) {
            c.check();
            Lien l = c.liens.get(lienId);
            if (l == null) {
                return new LienUnknown();
            }
            Instant now = clock.instant();
            l = c.current(l, now);
            return switch (l.status()) {
                case RELEASED -> new LienReleased(l, true);
                case EXPIRED -> new LienNotReleasable(l);
                case ACTIVE -> {
                    if (l.releaseRestriction() != satisfied) {
                        yield new RestrictionNotMet(l);
                    }
                    Lien released = l.released(now);
                    c.liens.put(lienId, released);
                    yield new LienReleased(released, false);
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
            c.log(a, "DEBIT", h.amount(), "HOLD_CAPTURE", h.reference(), h.holdId(), null, null, null, null, clock.instant(), businessDate());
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
            return new CoreAccount(a.id, a.customerId, a.productCode, a.currency, a.status, c.restrictions(a, clock.instant()), Money.ofMinor(a.currency, a.balanceMinor),
                    Money.ofMinor(a.currency, c.available(a, clock.instant())), businessDate(), a.holderName,
                    c.activeLiens(a, clock.instant()));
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
        if (request.entryType() != null && !CoreEntry.TYPES.contains(request.entryType())) {
            throw ProblemException.validation("entryType", "must be one of " + CoreEntry.TYPES);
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
            // One leg per reference and direction (#591): a book transfer inside the bank is one reference with a debit leg on
            // one account and a credit leg on another.
            String leg = request.reference() + " " + request.direction();
            BookingRequest stored = c.bookings.get(leg);
            if (stored != null) {
                if (!stored.equals(request) || !accountId.equals(c.bookedOn.get(leg))) {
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
                long locked = c.lienTotal(a, now);
                if (a.balanceMinor - minor < locked) {
                    throw ProblemException.unprocessable("CORE_FUNDS_LOCKED", "Funds are locked",
                            "The debit would take the balance below the active liens.");
                }
                if (h != null && h.accountId().equals(a.id) && c.current(h, now).status() == HoldStatus.ACTIVE) {
                    c.holds.put(h.holdId(), h.withStatus(HoldStatus.CONSUMED)); // the debit takes the earmarked money
                }
                a.balanceMinor -= minor;
            } else {
                a.balanceMinor += minor;
            }
            String type = request.entryType() != null ? request.entryType()
                    : "CREDIT".equals(request.direction()) ? "CREDIT" : request.holdId() != null ? "HOLD_CAPTURE" : "PAYMENT";
            c.log(a, request.direction(), request.amount(), type, request.reference(), request.holdId(), request.endToEndId(),
                    request.counterpartyName(), request.payerNote(), request.description(), now, businessDate());
            c.bookings.put(leg, request);
            c.bookedOn.put(leg, accountId);
            return booking(c, a, request, false, now);
        }
    }

    private static Booking booking(TenantCore c, Acc a, BookingRequest r, boolean replayed, Instant now) {
        return new Booking(r.reference(), a.id, r.direction(), r.amount(), r.holdId(), replayed, Money.ofMinor(a.currency, a.balanceMinor),
                Money.ofMinor(a.currency, c.available(a, now)));
    }

    @Override
    public java.time.Instant advanceClock(java.time.Duration by) {
        if (clock instanceof AdvanceableClock movable) {
            return movable.advance(by);
        }
        throw new IllegalStateException("this core's clock cannot be moved");
    }

    @Override
    public String describe(String tenantId) {
        TenantCore c = core(tenantId);
        synchronized (c) {
            return "available=" + c.available + " nativeIdempotency=" + c.nativeIdempotency + " nextPlaceTimeout="
                    + (c.nextPlaceTimeout == null ? "none" : c.nextPlaceTimeout) + " holds=" + c.holds.size() + " liens=" + c.liens.size() + " bookings=" + c.bookings.size();
        }
    }

    @Override
    public void reset(String tenantId) {
        tenants.remove(tenantId);
    }

    // ---- state ------------------------------------------------------------------------------------------------------------

    private record Stored(CoreEntry entry) {
    }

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
        final Map<String, Lien> liens = new LinkedHashMap<>();
        final Map<String, String> byKey = new HashMap<>();
        final Map<String, BookingRequest> bookings = new HashMap<>();
        final Map<String, String> bookedOn = new HashMap<>();
        final List<Stored> entries = new ArrayList<>();
        long entrySequence;
        boolean available = true;
        boolean nativeIdempotency;
        String nextPlaceTimeout;
        long holdSequence;
        long lienSequence;

        TenantCore(SimulatedCoreProperties props) {
            props.accounts().forEach(a -> accounts.put(a.id(), new Acc(a)));
            nativeIdempotency = props.nativeIdempotency();
        }

        /** Appends an entry to the account's log after its balance moved; text is cleaned and masked here, once. */
        void log(Acc a, String direction, Money amount, String type, String reference, String holdId, String endToEndId,
                 String counterparty, String payerNote, String description, Instant postedAt, LocalDate bookingDate) {
            String masked = EntryText.mask(counterparty);
            String note = "CREDIT".equals(direction) ? EntryText.clean(payerNote, EntryText.NOTE_MAX) : null;
            String text = masked == null ? EntryText.clean(description, EntryText.NOTE_MAX) : null;
            entries.add(new Stored(new CoreEntry("ENT-" + String.format(Locale.ROOT, "%06d", ++entrySequence), a.id, direction, amount, type,
                    bookingDate, bookingDate, postedAt, reference, endToEndId, holdId, masked, note, text,
                    Money.ofMinor(a.currency, a.balanceMinor))));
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

        Lien current(Lien l, Instant now) {
            return l.status() == LienStatus.ACTIVE && !l.locksAt(now) ? l.withStatus(LienStatus.EXPIRED) : l;
        }

        List<Lien> activeLiens(Acc a, Instant now) {
            return liens.values().stream().filter(l -> l.accountId().equals(a.id) && l.locksAt(now)).toList();
        }

        /** The account's restrictions, plus LIEN_PRESENT while a lien locks funds. */
        List<String> restrictions(Acc a, Instant now) {
            List<String> r = new ArrayList<>(a.restrictions);
            if (!activeLiens(a, now).isEmpty() && !r.contains("LIEN_PRESENT")) {
                r.add("LIEN_PRESENT");
            }
            return List.copyOf(r);
        }

        long lienTotal(Acc a, Instant now) {
            return activeLiens(a, now).stream().mapToLong(l -> l.amount().minorUnits()).sum();
        }

        long available(Acc a, Instant now) {
            long held = holds.values().stream()
                    .filter(h -> h.accountId().equals(a.id) && h.earmarksAt(now))
                    .mapToLong(h -> h.amount().minorUnits())
                    .sum();
            return a.balanceMinor - held - lienTotal(a, now);
        }
    }
}
