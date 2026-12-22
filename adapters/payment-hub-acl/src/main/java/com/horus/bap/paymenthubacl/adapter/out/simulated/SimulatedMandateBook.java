package com.horus.bap.paymenthubacl.adapter.out.simulated;

import com.horus.bap.commons.money.Money;
import com.horus.bap.paymenthubacl.application.port.in.HubSimulatorControl.DebitResult;
import com.horus.bap.paymenthubacl.application.port.in.HubSimulatorControl.MandateRequest;
import com.horus.bap.paymenthubacl.application.port.out.PaymentHubBackend.MandateDone;
import com.horus.bap.paymenthubacl.application.port.out.PaymentHubBackend.MandateLimitInvalid;
import com.horus.bap.paymenthubacl.application.port.out.PaymentHubBackend.AccountStateApplied;
import com.horus.bap.paymenthubacl.application.port.out.PaymentHubBackend.AccountStateOutcome;
import com.horus.bap.paymenthubacl.application.port.out.PaymentHubBackend.AccountStateStale;
import com.horus.bap.paymenthubacl.application.port.out.PaymentHubBackend.AccountStateTooMany;
import com.horus.bap.paymenthubacl.application.port.out.PaymentHubBackend.MandateStepUpRequired;
import com.horus.bap.paymenthubacl.application.port.out.PaymentHubBackend.MandateOutcome;
import com.horus.bap.paymenthubacl.application.port.out.PaymentHubBackend.MandateRequestLapsed;
import com.horus.bap.paymenthubacl.application.port.out.PaymentHubBackend.MandateStateConflict;
import com.horus.bap.paymenthubacl.application.port.out.PaymentHubBackend.MandateUnknown;
import com.horus.bap.paymenthubacl.domain.model.Mandate;
import com.horus.bap.paymenthubacl.domain.model.Mandate.Status;
import com.horus.bap.paymenthubacl.domain.model.MandateNotice;
import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Optional;
import java.util.concurrent.ConcurrentHashMap;
import java.util.function.Supplier;

/**
 * The GIRO mandates of the {@code simulated} hub, one book per tenant (#313, #314). It holds the state machine of
 * {@code docs/architecture/giro-mandate-contract-design.md} section 2: a request is PENDING_APPROVAL; the customer approves it
 * with a limit (never above the request, D-112), rejects it or lets it lapse to EXPIRED at the request's own expiry; an ACTIVE
 * mandate changes its limit and ends only by cancellation, by the customer, the biller or the bank. A mandate has no expiry (D-117).
 *
 * <p>Every call returns the notices the hub must advise ({@code mandate.requested}, {@code mandate.changed},
 * {@code debit.advised}); the caller delivers them after the call, so a lapse seen on a read is advised too. A repeat of an action
 * already done answers the same state and advises nothing.
 */
final class SimulatedMandateBook {

    /** Start time of this hub process in base 36, so a restart never reuses a mandate id a payments service may still hold. */
    private static final String RUN = Long.toString(System.currentTimeMillis() / 1000, 36).toUpperCase(Locale.ROOT);

    /** What a call answers and what the hub must advise because of it. */
    record Applied<T>(T answer, List<MandateNotice> notices) {
    }

    private final Clock clock;
    private final java.time.ZoneId zone;
    private final Supplier<String> messageIds;
    private final SimulatedHubProperties.Mandates settings;
    private final Map<String, Book> tenants = new ConcurrentHashMap<>();

    SimulatedMandateBook(SimulatedHubProperties.Mandates settings, java.time.ZoneId zone, Clock clock, Supplier<String> messageIds) {
        this.settings = settings;
        this.zone = zone;
        this.clock = clock;
        this.messageIds = messageIds;
    }

    private Book book(String tenantId) {
        return tenants.computeIfAbsent(tenantId, t -> new Book());
    }

    void reset(String tenantId) {
        tenants.remove(tenantId);
    }

    /** The life of a request at this tenant: the lesser of the organisation's expiry and the bank's maximum. */
    Duration requestLifetime(String tenantId, Duration organisationTtl) {
        Duration org = organisationTtl == null ? settings.organisationTtl() : organisationTtl;
        Duration bank = settings.bankMax(tenantId);
        return org.compareTo(bank) <= 0 ? org : bank;
    }

    // ---- raise a request ----------------------------------------------------------------------------------------------

    Applied<Mandate> raise(String tenantId, MandateRequest in) {
        Book b = book(tenantId);
        Instant now = clock.instant();
        Duration life = requestLifetime(tenantId, in.ttl());
        synchronized (b) {
            String id = "MND-" + RUN + "-" + String.format(Locale.ROOT, "%06d", ++b.sequence);
            Mandate m = new Mandate(id, 1, Status.PENDING_APPROVAL, in.customerId(), in.accountId(), in.billerId(), in.billerName(),
                    in.billerReference(), in.requestedLimit(), null, now, now.plus(life), null, null, false, null);
            b.mandates.put(id, m);
            return new Applied<>(m, List.of(new MandateNotice.Requested(messageIds.get(), m)));
        }
    }

    // ---- reads ------------------------------------------------------------------------------------------------------

    Applied<List<Mandate>> list(String tenantId, String customerId, Status status) {
        Book b = book(tenantId);
        synchronized (b) {
            List<MandateNotice> notices = new ArrayList<>();
            List<Mandate> out = b.mandates.keySet().stream().toList().stream()
                    .map(id -> lapseIfDue(b, id, notices))
                    .filter(m -> m.customerId().equals(customerId) && (status == null || m.status() == status))
                    .sorted(Comparator.comparing(Mandate::requestedAt).thenComparing(Mandate::mandateId).reversed())
                    .limit(50).toList();
            return new Applied<>(out, notices);
        }
    }

    Applied<Optional<Mandate>> get(String tenantId, String customerId, String mandateId) {
        Book b = book(tenantId);
        synchronized (b) {
            List<MandateNotice> notices = new ArrayList<>();
            Mandate m = b.mandates.containsKey(mandateId) ? lapseIfDue(b, mandateId, notices) : null;
            return new Applied<>(m != null && m.customerId().equals(customerId) ? Optional.of(m) : Optional.empty(), notices);
        }
    }

    // ---- the customer's actions -------------------------------------------------------------------------------------

    Applied<MandateOutcome> approve(String tenantId, String customerId, String mandateId, Money limit) {
        return act(tenantId, customerId, mandateId, (b, m, now, notices) -> {
            if (m.status() == Status.ACTIVE) {
                return m.perDebitLimit() != null && m.perDebitLimit().equals(limit) ? new MandateDone(m) : new MandateStateConflict(m.status());
            }
            if (m.status() == Status.EXPIRED) {
                return new MandateRequestLapsed();
            }
            if (m.status() != Status.PENDING_APPROVAL) {
                return new MandateStateConflict(m.status());
            }
            if (!withinRequest(m, limit)) {
                return new MandateLimitInvalid();
            }
            Mandate next = m.with(Status.ACTIVE, m.version() + 1, limit, now, null);
            AccountMark mark = b.accounts.get(m.accountId());
            if (mark != null && ("FROZEN".equals(mark.state()) || "RESTRICTED".equals(mark.state()))) {
                // approved on an account the bank has stopped: starts suspended by this mechanism, so ACTIVE resumes it
                next = next.withSuspension(next.version(), true, "FROZEN".equals(mark.state()) ? "ACCOUNT_FROZEN" : "ACCOUNT_RESTRICTED");
            }
            b.mandates.put(mandateId, next);
            notices.add(changed(next, "APPROVED", "CUSTOMER", now));
            return new MandateDone(next);
        });
    }

    Applied<MandateOutcome> setLimit(String tenantId, String customerId, String mandateId, Money limit, boolean stepUpProved) {
        return act(tenantId, customerId, mandateId, (b, m, now, notices) -> {
            if (m.status() != Status.ACTIVE) {
                return new MandateStateConflict(m.status());
            }
            if (!withinRequest(m, limit)) {
                return new MandateLimitInvalid();
            }
            if (limit.equals(m.perDebitLimit())) {
                return new MandateDone(m);
            }
            if (limit.compareTo(m.perDebitLimit()) > 0 && !stepUpProved) {
                return new MandateStepUpRequired();
            }
            Mandate next = m.with(Status.ACTIVE, m.version() + 1, limit, m.decidedAt(), null);
            b.mandates.put(mandateId, next);
            notices.add(changed(next, "LIMIT_CHANGED", "CUSTOMER", now));
            return new MandateDone(next);
        });
    }

    Applied<MandateOutcome> reject(String tenantId, String customerId, String mandateId) {
        return act(tenantId, customerId, mandateId, (b, m, now, notices) -> {
            if (m.status() == Status.REJECTED) {
                return new MandateDone(m);
            }
            if (m.status() == Status.EXPIRED) {
                return new MandateRequestLapsed();
            }
            if (m.status() != Status.PENDING_APPROVAL) {
                return new MandateStateConflict(m.status());
            }
            Mandate next = m.with(Status.REJECTED, m.version() + 1, null, now, "CUSTOMER");
            b.mandates.put(mandateId, next);
            notices.add(changed(next, "REJECTED", "CUSTOMER", now));
            return new MandateDone(next);
        });
    }

    Applied<MandateOutcome> cancel(String tenantId, String customerId, String mandateId) {
        return act(tenantId, customerId, mandateId, (b, m, now, notices) -> {
            if (m.status() == Status.CANCELLED) {
                return new MandateDone(m);
            }
            if (m.status() != Status.ACTIVE) {
                return new MandateStateConflict(m.status());
            }
            Mandate next = m.with(Status.CANCELLED, m.version() + 1, m.perDebitLimit(), m.decidedAt(), "CUSTOMER");
            b.mandates.put(mandateId, next);
            notices.add(changed(next, "CANCELLED", "CUSTOMER", now));
            return new MandateDone(next);
        });
    }

    // ---- the biller's actions ---------------------------------------------------------------------------------------

    /** @return the mandate after the change; empty when it is unknown; a mandate that is not ACTIVE comes back unchanged */
    Applied<Optional<Mandate>> billerCancel(String tenantId, String mandateId) {
        Book b = book(tenantId);
        Instant now = clock.instant();
        synchronized (b) {
            List<MandateNotice> notices = new ArrayList<>();
            if (!b.mandates.containsKey(mandateId)) {
                return new Applied<>(Optional.empty(), notices);
            }
            Mandate m = lapseIfDue(b, mandateId, notices);
            if (m.status() == Status.ACTIVE) {
                m = m.with(Status.CANCELLED, m.version() + 1, m.perDebitLimit(), m.decidedAt(), "BILLER");
                b.mandates.put(mandateId, m);
                notices.add(changed(m, "CANCELLED", "BILLER", now));
            }
            return new Applied<>(Optional.of(m), notices);
        }
    }

    /** The scheduled lapse of a request nobody answered. */
    Applied<Void> lapse(String tenantId, String mandateId) {
        Book b = book(tenantId);
        synchronized (b) {
            List<MandateNotice> notices = new ArrayList<>();
            if (b.mandates.containsKey(mandateId)) {
                lapseIfDue(b, mandateId, notices);
            }
            return new Applied<>(null, notices);
        }
    }

    // ---- the bank's account state -------------------------------------------------------------------------------------

    /**
     * Freezing or restricting suspends the account's ACTIVE mandates; ACTIVE resumes exactly the ones suspended here (the flag is
     * only ever set by this call, so a mandate stopped any other way is never resumed); CLOSED cancels them (BANK). All or nothing:
     * more than {@link com.horus.bap.paymenthubacl.application.port.out.PaymentHubBackend#MAX_ACCOUNT_STATE_MANDATES} to change
     * changes none. A call whose {@code stateVersion} is below the last applied for the account, or equal with another state, is stale.
     */
    Applied<AccountStateOutcome> applyAccountState(String tenantId, String accountId, String state, Long stateVersion) {
        Book b = book(tenantId);
        Instant now = clock.instant();
        synchronized (b) {
            List<MandateNotice> notices = new ArrayList<>();
            AccountMark last = b.accounts.get(accountId);
            if (last != null && last.version() != null
                    && (stateVersion < last.version() || stateVersion.equals(last.version()) && !state.equals(last.state()))) {
                return new Applied<>(new AccountStateStale(), notices);
            }
            List<String> due = new ArrayList<>(b.mandates.keySet());
            List<String> changing = due.stream().map(id -> lapseIfDue(b, id, notices))
                    .filter(m -> m.accountId().equals(accountId) && m.status() == Status.ACTIVE
                            && ("ACTIVE".equals(state) ? m.suspended() : "CLOSED".equals(state) || !m.suspended()))
                    .map(Mandate::mandateId).toList();
            if (changing.size() > com.horus.bap.paymenthubacl.application.port.out.PaymentHubBackend.MAX_ACCOUNT_STATE_MANDATES) {
                return new Applied<>(new AccountStateTooMany(), notices);
            }
            for (String id : changing) {
                Mandate m = b.mandates.get(id);
                Mandate next;
                String change;
                switch (state) {
                    case "ACTIVE" -> {
                        next = m.withSuspension(m.version() + 1, false, null);
                        change = "RESUMED";
                    }
                    case "CLOSED" -> {
                        next = m.with(Status.CANCELLED, m.version() + 1, m.perDebitLimit(), m.decidedAt(), "BANK")
                                .withSuspension(m.version() + 1, false, null);
                        change = "CANCELLED";
                    }
                    default -> {
                        next = m.withSuspension(m.version() + 1, true, "FROZEN".equals(state) ? "ACCOUNT_FROZEN" : "ACCOUNT_RESTRICTED");
                        change = "SUSPENDED";
                    }
                }
                b.mandates.put(id, next);
                notices.add(changed(next, change, "BANK", now));
            }
            b.accounts.put(accountId, new AccountMark(stateVersion, state));
            return new Applied<>(new AccountStateApplied(changing), notices);
        }
    }

    private record AccountMark(Long version, String state) {
    }

    // ---- a collection ---------------------------------------------------------------------------------------------------

    /** What the hub decides before it asks the core: the mandate, or why there is none. */
    sealed interface Pre permits Unknown, BadCurrency, Decided, Pending {
    }

    record Unknown() implements Pre {
    }

    record BadCurrency() implements Pre {
    }

    /** Already advised under this debit id, or refused without needing the core. */
    record Decided(DebitResult result, List<MandateNotice> notices) implements Pre {
    }

    /** The mandate is ACTIVE and the amount is within its limit; the funds check is next. */
    record Pending(Mandate mandate) implements Pre {
    }

    Applied<Pre> decideDebit(String tenantId, String mandateId, Money amount, String debitId) {
        Book b = book(tenantId);
        Instant now = clock.instant();
        synchronized (b) {
            List<MandateNotice> notices = new ArrayList<>();
            if (!b.mandates.containsKey(mandateId)) {
                return new Applied<>(new Unknown(), notices);
            }
            Mandate m = lapseIfDue(b, mandateId, notices);
            DebitResult first = b.debits.get(debitId);
            if (first != null) {
                return new Applied<>(new Decided(first, List.of()), notices);
            }
            if (!m.requestedLimit().currency().equals(amount.currency())) {
                return new Applied<>(new BadCurrency(), notices);
            }
            if (m.status() != Status.ACTIVE || m.suspended()) {
                return refused(b, m, amount, debitId, "NO_MANDATE", "MD01", now, notices);
            }
            if (amount.compareTo(m.perDebitLimit()) > 0) {
                return refused(b, m, amount, debitId, "LIMIT_EXCEEDED", "AM14", now, notices);
            }
            return new Applied<>(new Pending(m), notices);
        }
    }

    /** Records the advice once; a debit id already advised answers the first result. */
    Applied<DebitResult> advise(String tenantId, Mandate m, Money amount, String debitId, String reason, String iso) {
        Book b = book(tenantId);
        Instant now = clock.instant();
        synchronized (b) {
            DebitResult first = b.debits.get(debitId);
            if (first != null) {
                return new Applied<>(first, List.of());
            }
            DebitResult result = reason == null ? new DebitResult(debitId, "ACCEPTED", null, null)
                    : new DebitResult(debitId, "REFUSED", reason, iso);
            b.debits.put(debitId, result);
            return new Applied<>(result, List.of(new MandateNotice.DebitAdvised(messageIds.get(), debitId, m, amount, result.outcome(),
                    reason, iso, now, reason == null ? java.time.LocalDate.ofInstant(now, zone) : null)));
        }
    }

    private Applied<Pre> refused(Book b, Mandate m, Money amount, String debitId, String reason, String iso, Instant now,
                                 List<MandateNotice> notices) {
        DebitResult result = new DebitResult(debitId, "REFUSED", reason, iso);
        b.debits.put(debitId, result);
        notices.add(new MandateNotice.DebitAdvised(messageIds.get(), debitId, m, amount, "REFUSED", reason, iso, now, null));
        return new Applied<>(new Decided(result, List.of()), notices);
    }

    // ---- helpers ---------------------------------------------------------------------------------------------------

    private interface Action {
        MandateOutcome run(Book b, Mandate m, Instant now, List<MandateNotice> notices);
    }

    private Applied<MandateOutcome> act(String tenantId, String customerId, String mandateId, Action action) {
        Book b = book(tenantId);
        Instant now = clock.instant();
        synchronized (b) {
            List<MandateNotice> notices = new ArrayList<>();
            if (!b.mandates.containsKey(mandateId)) {
                return new Applied<>(new MandateUnknown(), notices);
            }
            Mandate m = lapseIfDue(b, mandateId, notices);
            if (!m.customerId().equals(customerId)) {
                return new Applied<>(new MandateUnknown(), notices); // another customer's mandate is "not found" (hub contract 1.2)
            }
            return new Applied<>(action.run(b, m, now, notices), notices);
        }
    }

    /** A request not answered by its own expiry becomes EXPIRED, advised once. */
    private Mandate lapseIfDue(Book b, String mandateId, List<MandateNotice> notices) {
        Mandate m = b.mandates.get(mandateId);
        Instant now = clock.instant();
        if (m.status() == Status.PENDING_APPROVAL && !now.isBefore(m.requestExpiresAt())) {
            Mandate next = m.with(Status.EXPIRED, m.version() + 1, null, now, "EXPIRY");
            b.mandates.put(mandateId, next);
            notices.add(changed(next, "EXPIRED", "EXPIRY", now));
            return next;
        }
        return m;
    }

    private MandateNotice changed(Mandate m, String change, String by, Instant at) {
        return new MandateNotice.Changed(messageIds.get(), m, change, by, at);
    }

    private static boolean withinRequest(Mandate m, Money limit) {
        return limit != null && limit.currency().equals(m.requestedLimit().currency()) && !limit.isNegative() && !limit.isZero()
                && limit.compareTo(m.requestedLimit()) <= 0;
    }

    private static final class Book {
        final Map<String, Mandate> mandates = new LinkedHashMap<>();
        final Map<String, DebitResult> debits = new LinkedHashMap<>();
        final Map<String, AccountMark> accounts = new LinkedHashMap<>();
        long sequence;
    }
}
