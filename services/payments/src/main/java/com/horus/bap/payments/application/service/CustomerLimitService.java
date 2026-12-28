package com.horus.bap.payments.application.service;

import com.horus.bap.commons.money.Money;
import com.horus.bap.commons.web.ProblemException;
import com.horus.bap.payments.application.port.in.CustomerLimitUseCase;
import com.horus.bap.payments.application.port.out.BankLimitStore;
import com.horus.bap.payments.application.port.out.CustomerLimitEvents;
import com.horus.bap.payments.application.port.out.CustomerLimitStore;
import com.horus.bap.payments.application.port.out.CustomerStepUp;
import com.horus.bap.payments.application.port.out.LimitStore;
import com.horus.bap.payments.application.port.out.Transactions;
import com.horus.bap.payments.domain.model.BankLimitCap;
import com.horus.bap.payments.domain.model.CustomerLimit;
import com.horus.bap.payments.domain.model.CustomerLimitAudit;
import com.horus.bap.payments.domain.model.CustomerLimitAudit.Action;
import com.horus.bap.payments.domain.model.LimitCounter;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.time.Clock;
import java.time.Instant;
import java.time.ZoneId;
import java.util.ArrayList;
import java.util.Base64;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.TreeSet;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

/**
 * Customer-set lower limits (#300, D-104, D-108). A customer's limit sits on top of the bank's ALL and channel caps and the rule set and
 * can only lower them; the payment check takes the lowest. Lowering applies at once. Raising needs the customer's step-up, spent once at
 * iam, and then waits; until the wait has elapsed the lower limit stays in force. Every change writes an audit row and an outbox event in
 * one transaction. iam is called outside any transaction.
 */
public class CustomerLimitService implements CustomerLimitUseCase {

    private static final Logger LOG = LoggerFactory.getLogger(CustomerLimitService.class);

    private final CustomerLimitStore store;
    private final BankLimitStore bankCaps;
    private final LimitStore counters;
    private final CustomerStepUp stepUp;
    private final CustomerLimitEvents events;
    private final Transactions tx;
    private final Clock clock;
    private final ZoneId businessZone;
    private final CustomerLimitPolicy policy;
    private final LimitTypes types;
    private final AlertService alerts;

    public CustomerLimitService(CustomerLimitStore store, BankLimitStore bankCaps, LimitStore counters, CustomerStepUp stepUp,
                                CustomerLimitEvents events, Transactions tx, Clock clock, ZoneId businessZone, CustomerLimitPolicy policy,
                                LimitTypes types, AlertService alerts) {
        this.types = types;
        this.alerts = alerts;
        this.store = store;
        this.bankCaps = bankCaps;
        this.counters = counters;
        this.stepUp = stepUp;
        this.events = events;
        this.tx = tx;
        this.clock = clock;
        this.businessZone = businessZone;
        this.policy = policy;
    }

    @Override
    public List<View> list(String tenantId, String customerId) {
        requireEnabled();
        Instant now = clock.instant();
        Map<String, CustomerLimit> mine = new LinkedHashMap<>();
        store.list(tenantId, customerId).forEach(l -> mine.put(l.limitType(), l));
        List<View> views = new ArrayList<>();
        for (String type : new TreeSet<>(policy.limitTypes())) {
            CustomerLimit row = mine.get(type);
            Money used = counters.findCounter(tenantId, customerId, type, now.atZone(businessZone).toLocalDate(), policy.currency())
                    .map(LimitCounter::reserved).orElse(Money.zero(policy.currency()));
            views.add(new View(type, policy.currency(), bankMaximum(tenantId, type).orElse(null), row == null ? null : row.effective(),
                    used, row != null && row.waiting() ? row : null));
        }
        return List.copyOf(views);
    }

    @Override
    public CustomerLimit set(String tenantId, String customerId, String key, String type, Money requested, String stepUpToken,
                             String correlationId) {
        requireEnabled();
        String limitType = requireType(type);
        if (requested == null || requested.isNegative() || requested.isZero()) {
            throw ProblemException.validation("limit", "must be more than zero");
        }
        if (!requested.currency().getCurrencyCode().equals(policy.currency())) {
            throw ProblemException.validation("limit.currency", "must be " + policy.currency());
        }
        Optional<Money> max = bankMaximum(tenantId, limitType);
        if (max.isPresent() && requested.compareTo(max.get()) > 0) {
            throw ProblemException.unprocessable("LIMIT_ABOVE_BANK_MAXIMUM", "Above the bank's maximum",
                    "The most you can set is " + display(max.get()) + " a day. Nothing was changed.");
        }
        Optional<CustomerLimit> seen = store.find(tenantId, customerId, limitType);
        if (seen.isPresent() && requested.compareTo(seen.get().effective()) > 0) {
            if (seen.get().waiting() && requested.equals(seen.get().pending())) {
                return seen.get();
            }
            return raise(tenantId, customerId, key, limitType, requested, stepUpToken, correlationId);
        }
        return lower(tenantId, customerId, limitType, requested, correlationId);
    }

    private CustomerLimit lower(String tenantId, String customerId, String limitType, Money requested, String correlationId) {
        Instant now = clock.instant();
        return tx.inTransaction(() -> {
            CustomerLimit row = store.findForUpdate(tenantId, customerId, limitType).map(l -> materialise(l, now, correlationId)).orElse(null);
            if (row == null) {
                CustomerLimit created = CustomerLimit.lowered(tenantId, customerId, limitType, requested);
                if (store.insert(created, now)) {
                    audit(created, Action.LOWERED, customerId, null, requested, null, null, null, now);
                    events.lowered(created, null, correlationId);
                    return created;
                }
                // Another request of the same customer created it first: take the lock and go on from its row.
                row = store.findForUpdate(tenantId, customerId, limitType).orElseThrow();
            }
            Money previous = row.effective();
            if (requested.compareTo(previous) > 0) {
                // The limit moved under this request and it is a raise now; it needs a step-up, so nothing is changed.
                throw ProblemException.conflict("LIMIT_CHANGED", "Your limit changed while you were setting it. Check it and try again.");
            }
            if (requested.compareTo(previous) == 0 && !row.waiting()) {
                return row;
            }
            CustomerLimit next = row.withDaily(requested);
            if (!store.update(next, now)) {
                throw ProblemException.conflict("LIMIT_CHANGED", "Your limit changed while you were setting it. Check it and try again.");
            }
            if (row.waiting()) {
                audit(row, Action.RAISE_CANCELLED, customerId, row.daily(), row.pending(), row.pendingEffectiveAt(), row.pendingAuthRef(),
                        row.pendingAuthMethod(), now);
                events.raiseCancelled(next, row.pending(), correlationId);
            }
            if (requested.compareTo(previous) < 0) {
                audit(next, Action.LOWERED, customerId, previous, requested, null, null, null, now);
                events.lowered(next, previous, correlationId);
            }
            return store.find(tenantId, customerId, limitType).orElseThrow();
        });
    }

    private CustomerLimit raise(String tenantId, String customerId, String key, String limitType, Money requested, String stepUpToken,
                                String correlationId) {
        if (stepUpToken == null || stepUpToken.isBlank()) {
            throw ProblemException.unprocessable("STEP_UP_REQUIRED", "Confirm it's you first",
                    "Raising a limit needs your confirmation. Nothing was changed.");
        }
        CustomerStepUp.Consumed proof = spend(tenantId, customerId, key, stepUpToken, limitType, requested);
        Instant now = clock.instant();
        return tx.inTransaction(() -> {
            CustomerLimit row = store.findForUpdate(tenantId, customerId, limitType).map(l -> materialise(l, now, correlationId))
                    .orElseThrow(() -> ProblemException.conflict("LIMIT_CHANGED", "Your limit changed while you were setting it. Try again."));
            if (requested.compareTo(row.effective()) <= 0) {
                throw ProblemException.conflict("LIMIT_CHANGED", "Your limit changed while you were setting it. Check it and try again.");
            }
            if (!store.useStepUp(tenantId, proof.authorisationRef(), "limit:" + customerId + ":" + limitType, now)) {
                LOG.warn("customer limit {} raise refused: step-up {} was already used", limitType, proof.authorisationRef());
                throw stepUpInvalid();
            }
            Instant effectiveAt = now.plus(policy.raiseWait());
            CustomerLimit next = row.withPending(requested, now, effectiveAt, proof.authorisationRef(), proof.authMethod());
            if (!store.update(next, now)) {
                throw ProblemException.conflict("LIMIT_CHANGED", "Your limit changed while you were setting it. Check it and try again.");
            }
            audit(next, Action.RAISE_REQUESTED, customerId, row.daily(), requested, effectiveAt, proof.authorisationRef(), proof.authMethod(), now);
            CustomerLimit stored = store.find(tenantId, customerId, limitType).orElseThrow();
            events.raiseRequested(stored, correlationId);
            alerts.limitRaiseRequested(tenantId, customerId, limitType, requested, now, correlationId);
            return stored;
        });
    }

    @Override
    public CustomerLimit cancelRaise(String tenantId, String customerId, String type, String correlationId) {
        requireEnabled();
        String limitType = requireType(type);
        Instant now = clock.instant();
        return tx.inTransaction(() -> {
            CustomerLimit row = store.findForUpdate(tenantId, customerId, limitType).map(l -> materialise(l, now, correlationId))
                    .filter(CustomerLimit::waiting)
                    .orElseThrow(() -> ProblemException.conflict("LIMIT_NO_RAISE_WAITING", "There is no higher limit waiting to start."));
            CustomerLimit kept = row.withDaily(row.daily());
            if (!store.update(kept, now)) {
                throw ProblemException.conflict("LIMIT_CHANGED", "Your limit changed. Check it and try again.");
            }
            audit(row, Action.RAISE_CANCELLED, customerId, row.daily(), row.pending(), row.pendingEffectiveAt(), row.pendingAuthRef(),
                    row.pendingAuthMethod(), now);
            CustomerLimit stored = store.find(tenantId, customerId, limitType).orElseThrow();
            events.raiseCancelled(stored, row.pending(), correlationId);
            return stored;
        });
    }

    @Override
    public int applyDue(int batch) {
        if (!policy.enabled()) {
            return 0;
        }
        Instant now = clock.instant();
        return tx.inTransaction(() -> {
            int done = 0;
            for (CustomerLimit due : store.claimDueForUpdate(batch)) {
                materialise(due, now, null);
                done++;
            }
            return done;
        });
    }

    /** A raise whose wait has elapsed becomes the limit in force, with its audit row and event. Run under the row lock. */
    private CustomerLimit materialise(CustomerLimit row, Instant now, String correlationId) {
        if (row.pending() == null || !row.pendingDue()) {
            return row;
        }
        CustomerLimit applied = row.applied();
        if (!store.update(applied, now)) {
            throw ProblemException.conflict("LIMIT_CHANGED", "Your limit changed. Check it and try again.");
        }
        audit(applied, Action.RAISE_APPLIED, CustomerLimitAudit.SYSTEM, row.daily(), row.pending(), row.pendingEffectiveAt(),
                row.pendingAuthRef(), row.pendingAuthMethod(), now);
        CustomerLimit stored = store.find(row.tenantId(), row.partyId(), row.limitType()).orElseThrow();
        events.raiseApplied(stored, row.daily(), correlationId);
        alerts.limitRaised(stored.tenantId(), stored.partyId(), stored.limitType(), stored.daily(), row.pendingEffectiveAt(), now,
                correlationId);
        return stored;
    }

    private void audit(CustomerLimit l, Action action, String actor, Money previous, Money next, Instant effectiveAt, String ref,
                       String method, Instant now) {
        store.audit(new CustomerLimitAudit(l.tenantId(), l.partyId(), l.limitType(), action, actor, previous, next, effectiveAt, ref, method, now));
    }

    /** The strictest daily cap of the type over every channel: the most a customer can set, whichever channel they pay by. */
    private Optional<Money> bankMaximum(String tenantId, String limitType) {
        Money strictest = null;
        for (BankLimitCap cap : bankCaps.findApplicableCaps(tenantId, types.names(limitType), null)) {
            if (!cap.dailyLimit().currency().getCurrencyCode().equals(policy.currency())) {
                throw new IllegalStateException("the bank cap for " + limitType + " is in " + cap.dailyLimit().currency() + ", not " + policy.currency());
            }
            if (strictest == null || cap.dailyLimit().compareTo(strictest) < 0) {
                strictest = cap.dailyLimit();
            }
        }
        return Optional.ofNullable(strictest);
    }

    private CustomerStepUp.Consumed spend(String tenantId, String customerId, String key, String token, String limitType, Money requested) {
        Map<String, String> binding = new LinkedHashMap<>();
        binding.put("limitType", limitType);
        binding.put("currency", requested.currency().getCurrencyCode());
        binding.put("amountMinor", Long.toString(requested.minorUnits()));
        CustomerStepUp.Outcome outcome;
        try {
            outcome = stepUp.consume(tenantId, customerId, "pay-limit-" + digest(tenantId, customerId, limitType, key), token,
                    policy.raiseAction(), binding);
        } catch (CustomerStepUp.Unavailable e) {
            LOG.warn("customer limit {} not raised: iam step-up unavailable ({})", limitType, e.getMessage());
            throw ProblemException.unavailable("STEP_UP_UNAVAILABLE",
                    "The step-up could not be checked; nothing changed. Repeat the call with the same key.");
        }
        return switch (outcome) {
            case CustomerStepUp.Consumed c -> c;
            case CustomerStepUp.Refused r -> {
                LOG.info("customer limit {} not raised: iam refused the step-up ({})", limitType, r.code());
                throw stepUpInvalid();
            }
        };
    }

    private void requireEnabled() {
        if (!policy.enabled()) {
            throw ProblemException.notFound("FEATURE_NOT_ENABLED", "Customer limits are not available.");
        }
    }

    /** The limit's own name: the row, the step-up binding, the audit and the event all use it, whichever name the caller sent. */
    private String requireType(String type) {
        String limitType = types.canonical(type);
        if (limitType == null || !policy.limitTypes().contains(limitType)) {
            throw ProblemException.notFound("LIMIT_TYPE_UNKNOWN", "There is no limit for this type of payment.");
        }
        return limitType;
    }

    private static ProblemException stepUpInvalid() {
        return ProblemException.unprocessable("STEP_UP_INVALID", "Step-up not accepted",
                "The step-up does not approve this change. Ask the customer to confirm again.");
    }

    private static String display(Money m) {
        return String.format(java.util.Locale.ROOT, "%s %,.2f", m.currency().getCurrencyCode(), m.amount());
    }

    private static String digest(String... parts) {
        try {
            byte[] d = MessageDigest.getInstance("SHA-256").digest(String.join("\n", parts).getBytes(StandardCharsets.UTF_8));
            return Base64.getUrlEncoder().withoutPadding().encodeToString(d);
        } catch (NoSuchAlgorithmException e) {
            throw new IllegalStateException("SHA-256 is not available", e);
        }
    }
}
