package com.horus.bap.payments.application.service;

import com.horus.bap.commons.money.Money;
import com.horus.bap.commons.web.ProblemException;
import com.horus.bap.payments.application.port.in.MandateNoticeUseCase;
import com.horus.bap.payments.application.port.in.MandateUseCase;
import com.horus.bap.payments.application.port.out.CustomerStepUp;
import com.horus.bap.payments.application.port.out.MandateEvents;
import com.horus.bap.payments.application.port.out.MandateHub;
import com.horus.bap.payments.application.port.out.MandateStore;
import com.horus.bap.payments.application.port.out.PaymentHub;
import com.horus.bap.payments.application.port.out.Transactions;
import com.horus.bap.payments.domain.model.Mandate;
import com.horus.bap.payments.domain.model.Mandate.Status;
import com.horus.bap.payments.domain.model.MandateDebit;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.time.Clock;
import java.time.Instant;
import java.time.ZoneId;
import java.util.Base64;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

/**
 * The customer's GIRO direct debits (#313, #314). The hub holds the mandate and decides every collection; this service keeps
 * no copy of a mandate, only the debits the hub advised and the customer's cancel that is not yet confirmed.
 *
 * <p>Order of work for approve, raise-limit and cancel: read the mandate (another customer's is "not found"), refuse what the
 * hub would refuse before a step-up is spent, spend the customer's step-up once at iam (binding rebuilt here from the stored
 * mandate and the request, never from what the app sent) and once locally, then the hub is asked outside any transaction, then
 * the audit and alert events commit. A {@code 504} from the hub leaves the outcome unknown: nothing is shown as done, and the same
 * request is repeated with the same key after the mandate is read. Lowering the limit and rejecting need no step-up (D-112).
 */
public class MandateService implements MandateUseCase, MandateNoticeUseCase {

    private static final Logger LOG = LoggerFactory.getLogger(MandateService.class);

    /** The step-up actions, set by profile (payments.mandates.*): approve, raise the limit, cancel. */
    public record Actions(String approve, String raiseLimit, String cancel) {
    }

    private final MandateHub hub;
    private final MandateStore store;
    private final CustomerStepUp stepUp;
    private final MandateEvents events;
    private final AlertService alerts;
    private final Transactions tx;
    private final Clock clock;
    private final Actions actions;
    private final int recentDebits;
    private final ZoneId zone;

    public MandateService(MandateHub hub, MandateStore store, CustomerStepUp stepUp, MandateEvents events, AlertService alerts, Transactions tx,
                          Clock clock, Actions actions, int recentDebits, ZoneId zone) {
        this.hub = hub;
        this.store = store;
        this.stepUp = stepUp;
        this.events = events;
        this.alerts = alerts;
        this.tx = tx;
        this.clock = clock;
        this.actions = actions;
        this.recentDebits = recentDebits;
        this.zone = zone;
    }

    // ---- reads ----------------------------------------------------------------------------------------------------------

    @Override
    public List<View> list(String tenantId, String customerId) {
        List<Mandate> mandates = fromHub(() -> hub.list(tenantId, customerId));
        Set<String> ids = new java.util.LinkedHashSet<>(mandates.stream().map(Mandate::mandateId).toList());
        Map<String, List<MandateDebit>> debits = store.recentDebits(tenantId, customerId, ids, recentDebits);
        Set<String> cancelling = store.cancelling(tenantId, customerId);
        return mandates.stream().map(m -> view(m, cancelling, debits)).toList();
    }

    @Override
    public View get(String tenantId, String customerId, String mandateId) {
        return viewOf(tenantId, customerId, load(tenantId, customerId, mandateId));
    }

    // ---- the customer's decisions --------------------------------------------------------------------------------------

    @Override
    public View approve(String tenantId, String customerId, String key, String mandateId, Money limit, String stepUpToken,
                        String correlationId) {
        Mandate m = load(tenantId, customerId, mandateId);
        if (m.status() == Status.ACTIVE && limit.equals(m.perDebitLimit())) {
            return viewOf(tenantId, customerId, m); // already approved at this limit: nothing to spend
        }
        if (m.status() == Status.EXPIRED || m.status() == Status.PENDING_APPROVAL && !m.open(clock.instant())) {
            throw requestExpired();
        }
        requireState(m, Status.PENDING_APPROVAL);
        requireWithinRequest(m, limit);
        Map<String, String> binding = binding(m);
        limitFacts(binding, limit);
        String ref = spend(tenantId, customerId, key, stepUpToken, actions.approve(), binding, "approve:" + mandateId);
        Mandate done = write(() -> hub.approve(tenantId, hubKey(tenantId, "approve", key), customerId, mandateId, limit), mandateId);
        tx.inTransaction(() -> {
            events.approved(tenantId, done, ref, correlationId);
            return null;
        });
        return viewOf(tenantId, customerId, done);
    }

    @Override
    public View reject(String tenantId, String customerId, String key, String mandateId, String correlationId) {
        Mandate m = load(tenantId, customerId, mandateId);
        if (m.status() == Status.REJECTED) {
            return viewOf(tenantId, customerId, m);
        }
        if (m.status() == Status.EXPIRED || m.status() == Status.PENDING_APPROVAL && !m.open(clock.instant())) {
            throw requestExpired();
        }
        requireState(m, Status.PENDING_APPROVAL);
        Mandate done = write(() -> hub.reject(tenantId, hubKey(tenantId, "reject", key), customerId, mandateId), mandateId);
        tx.inTransaction(() -> {
            events.rejected(tenantId, done, correlationId);
            return null;
        });
        return viewOf(tenantId, customerId, done);
    }

    @Override
    public View setLimit(String tenantId, String customerId, String key, String mandateId, Money limit, String stepUpToken,
                         String correlationId) {
        Mandate m = load(tenantId, customerId, mandateId);
        requireState(m, Status.ACTIVE);
        requireWithinRequest(m, limit);
        if (limit.equals(m.perDebitLimit())) {
            return viewOf(tenantId, customerId, m);
        }
        Money previous = m.perDebitLimit();
        String ref = null;
        if (limit.compareTo(previous) > 0) { // raising: the customer proves it again; lowering is always safe (D-112)
            if (stepUpToken == null || stepUpToken.isBlank()) {
                throw ProblemException.validation("stepUpToken", "is required to raise the limit");
            }
            Map<String, String> binding = binding(m);
            limitFacts(binding, limit);
            ref = spend(tenantId, customerId, key, stepUpToken, actions.raiseLimit(), binding, "limit:" + mandateId + ":" + limit);
        }
        String proof = ref;
        Mandate done = write(() -> hub.setLimit(tenantId, hubKey(tenantId, "limit", key), customerId, mandateId, limit, proof), mandateId);
        tx.inTransaction(() -> {
            events.limitChanged(tenantId, done, previous, proof, correlationId);
            return null;
        });
        return viewOf(tenantId, customerId, done);
    }

    @Override
    public View cancel(String tenantId, String customerId, String key, String mandateId, String stepUpToken, String correlationId) {
        Mandate m = load(tenantId, customerId, mandateId);
        if (m.status() == Status.CANCELLED) {
            return viewOf(tenantId, customerId, m);
        }
        requireState(m, Status.ACTIVE);
        String ref = spend(tenantId, customerId, key, stepUpToken, actions.cancel(), binding(m), "cancel:" + mandateId);
        store.markCancelling(tenantId, customerId, mandateId, clock.instant());
        Mandate done;
        try {
            done = write(() -> hub.cancel(tenantId, hubKey(tenantId, "cancel", key), customerId, mandateId), mandateId);
        } catch (ProblemException e) {
            if (e.status() != 503 && e.status() != 504) { // a refusal is final; an unknown outcome stays "cancelling"
                store.clearCancelling(tenantId, customerId, mandateId);
            }
            throw e;
        }
        tx.inTransaction(() -> {
            store.clearCancelling(tenantId, customerId, mandateId);
            events.cancelled(tenantId, done, ref, correlationId);
            return null;
        });
        return viewOf(tenantId, customerId, done);
    }

    // ---- what the hub tells us ---------------------------------------------------------------------------------------------

    @Override
    public boolean requested(String tenantId, String eventId, Mandate mandate) {
        return Boolean.TRUE.equals(tx.inTransaction(() -> {
            if (!store.firstSeen(tenantId, eventId, "payment-hub.mandate.requested.v1", mandate.mandateId(), clock.instant())) {
                return false;
            }
            events.requested(tenantId, mandate, eventId);
            Instant now = clock.instant();
            Instant expires = mandate.requestExpiresAt();
            if (expires != null && now.isBefore(expires)) {
                // A request that ends at midnight can last be answered the day before.
                alerts.mandateRequested(tenantId, mandate.customerId(), mandate.mandateId(), mandate.accountId(), mandate.billerName(),
                        expires.minusNanos(1).atZone(zone).toLocalDate(), now, eventId);
            }
            return true;
        }));
    }

    @Override
    public boolean changed(String tenantId, String eventId, Mandate mandate, String change, String changedBy) {
        return Boolean.TRUE.equals(tx.inTransaction(() -> {
            if (!store.firstSeen(tenantId, eventId, "payment-hub.mandate.changed.v1", mandate.mandateId(), clock.instant())) {
                return false;
            }
            if (mandate.status() == Status.CANCELLED) {
                store.clearCancelling(tenantId, mandate.customerId(), mandate.mandateId());
            }
            // The customer's own changes were audited when they were made; anything else is an alert the customer must see.
            boolean ended = mandate.status() == Status.CANCELLED || mandate.status() == Status.EXPIRED || mandate.status() == Status.REJECTED;
            if (ended && !"CUSTOMER".equals(changedBy)) {
                events.ended(tenantId, mandate, changedBy, eventId);
                alerts.mandateEnded(tenantId, mandate.customerId(), mandate.mandateId(), mandate.accountId(), mandate.billerName(), changedBy,
                        clock.instant(), eventId);
            }
            return true;
        }));
    }

    @Override
    public boolean debitAdvised(String eventId, MandateDebit debit) {
        return Boolean.TRUE.equals(tx.inTransaction(() -> {
            if (!store.firstSeen(debit.tenantId(), eventId, "payment-hub.debit.advised.v1", debit.mandateId(), clock.instant())) {
                return false;
            }
            if (store.insertDebit(debit)) {
                events.debitAdvised(debit, eventId);
                alerts.mandateDebit(debit.tenantId(), debit.customerId(), debit.debitId(), debit.mandateId(), debit.amount(),
                        "ACCEPTED".equals(debit.outcome()), debit.reasonCode(), clock.instant(), eventId);
            }
            return true;
        }));
    }

    // ---- helpers --------------------------------------------------------------------------------------------------------------

    private Mandate load(String tenantId, String customerId, String mandateId) {
        return fromHub(() -> hub.get(tenantId, customerId, mandateId)).orElseThrow(MandateService::notFound);
    }

    private View viewOf(String tenantId, String customerId, Mandate m) {
        Map<String, List<MandateDebit>> debits = store.recentDebits(tenantId, customerId, Set.of(m.mandateId()), recentDebits);
        return view(m, store.cancelling(tenantId, customerId), debits);
    }

    private static View view(Mandate m, Set<String> cancelling, Map<String, List<MandateDebit>> debits) {
        return new View(m, cancelling.contains(m.mandateId()) && m.status() == Status.ACTIVE, debits.getOrDefault(m.mandateId(), List.of()));
    }

    private <T> T fromHub(java.util.function.Supplier<T> call) {
        try {
            return call.get();
        } catch (PaymentHub.HubTimeout e) {
            LOG.warn("mandates not read: hub did not answer in time ({})", e.getMessage());
            throw hubTimeout();
        } catch (PaymentHub.HubDown e) {
            LOG.warn("mandates not read: hub unavailable ({})", e.getMessage());
            throw hubDown();
        }
    }

    /** A hub write. Missing is "not found"; a refusal is the hub's own code; no answer is never "done" (fail closed). */
    private Mandate write(java.util.function.Supplier<MandateHub.Outcome> call, String mandateId) {
        MandateHub.Outcome outcome;
        try {
            outcome = call.get();
        } catch (PaymentHub.HubTimeout e) {
            LOG.warn("mandate {} change: hub did not answer in time, outcome unknown ({})", mandateId, e.getMessage());
            throw hubTimeout();
        } catch (PaymentHub.HubDown e) {
            LOG.warn("mandate {} not changed: hub unavailable ({})", mandateId, e.getMessage());
            throw hubDown();
        }
        return switch (outcome) {
            case MandateHub.Changed c -> c.mandate();
            case MandateHub.Missing x -> throw notFound();
            case MandateHub.Refused r -> throw switch (r.code()) {
                case "MANDATE_STATE_CONFLICT" -> ProblemException.conflict(r.code(), "The direct debit is not in a state that allows this.");
                case "MANDATE_REQUEST_EXPIRED" -> requestExpired();
                case "MANDATE_LIMIT_EXCEEDS_REQUEST" -> limitTooHigh();
                default -> ProblemException.unprocessable("MANDATE_REFUSED", "Direct debit change refused", "The bank did not accept this change.");
            };
        };
    }

    private String spend(String tenantId, String customerId, String key, String token, String action, Map<String, String> binding,
                         String subject) {
        if (token == null || token.isBlank()) {
            throw ProblemException.validation("stepUpToken", "is required");
        }
        CustomerStepUp.Outcome outcome;
        try {
            outcome = stepUp.consume(tenantId, customerId, "pay-mandate-" + digest(tenantId, customerId, key), token, action, binding);
        } catch (CustomerStepUp.Unavailable e) {
            LOG.warn("mandate not changed: iam step-up unavailable ({})", e.getMessage());
            throw ProblemException.unavailable("STEP_UP_UNAVAILABLE",
                    "The step-up could not be checked; nothing was changed. Repeat the call with the same key.");
        }
        CustomerStepUp.Consumed used = switch (outcome) {
            case CustomerStepUp.Consumed c -> c;
            case CustomerStepUp.Refused r -> {
                LOG.info("mandate not changed: iam refused the step-up ({})", r.code());
                throw stepUpInvalid();
            }
        };
        if (!store.useStepUp(tenantId, used.authorisationRef(), subject, clock.instant())) {
            LOG.warn("mandate not changed: step-up {} was already used for something else", used.authorisationRef());
            throw stepUpInvalid();
        }
        return used.authorisationRef();
    }

    private static Map<String, String> binding(Mandate m) {
        Map<String, String> b = new LinkedHashMap<>();
        b.put("mandateId", m.mandateId());
        return b;
    }

    /** The limit the customer approves: the same two facts the money-limit step-ups bind. */
    private static void limitFacts(Map<String, String> binding, Money limit) {
        binding.put("currency", limit.currency().getCurrencyCode());
        binding.put("amountMinor", Long.toString(limit.minorUnits()));
    }

    private static void requireState(Mandate m, Status wanted) {
        if (m.status() != wanted) {
            throw ProblemException.conflict("MANDATE_STATE_CONFLICT", "This direct debit is " + m.status() + ", so this change does not apply.");
        }
    }

    private static void requireWithinRequest(Mandate m, Money limit) {
        if (limit.isNegative() || limit.isZero() || !limit.currency().equals(m.requestedLimit().currency())
                || limit.compareTo(m.requestedLimit()) > 0) {
            throw limitTooHigh();
        }
    }

    private static ProblemException notFound() {
        return ProblemException.notFound("MANDATE_NOT_FOUND", "There is no direct debit like this for you.");
    }

    private static ProblemException requestExpired() {
        return ProblemException.unprocessable("MANDATE_REQUEST_EXPIRED", "Request expired",
                "The organisation's request lapsed before it was answered. Ask the organisation to send it again.");
    }

    private static ProblemException limitTooHigh() {
        return ProblemException.unprocessable("MANDATE_LIMIT_EXCEEDS_REQUEST", "Limit too high",
                "The limit must be above zero and no more than the organisation asked for, in the same currency.");
    }

    private static ProblemException stepUpInvalid() {
        return ProblemException.unprocessable("STEP_UP_INVALID", "Step-up not accepted",
                "The customer's step-up does not approve this change. Ask the customer to confirm again.");
    }

    private static ProblemException hubDown() {
        return ProblemException.unavailable("HUB_UNAVAILABLE", "Direct debits are not available just now. Try again in a moment.");
    }

    private static ProblemException hubTimeout() {
        return new ProblemException(504, "HUB_TIMEOUT", "Hub timeout",
                "The bank's payment hub did not answer in time, so the result is not known. Check the direct debit, then repeat the request with the same key.");
    }

    static String hubKey(String tenantId, String operation, String key) {
        return "mnd-" + operation.charAt(0) + "-" + digest(tenantId, operation, key);
    }

    private static String digest(String... parts) {
        try {
            byte[] d = MessageDigest.getInstance("SHA-256").digest(String.join("\n", parts).getBytes(StandardCharsets.UTF_8));
            return Base64.getUrlEncoder().withoutPadding().encodeToString(d).substring(0, 43);
        } catch (NoSuchAlgorithmException e) {
            throw new IllegalStateException("SHA-256 is not available", e);
        }
    }
}
