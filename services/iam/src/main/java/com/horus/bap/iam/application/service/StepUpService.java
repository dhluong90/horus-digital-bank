package com.horus.bap.iam.application.service;

import com.horus.bap.iam.application.port.in.StepUpUseCase;
import com.horus.bap.iam.application.port.out.StepUpHasher;
import com.horus.bap.iam.application.port.out.StepUpJournal;
import com.horus.bap.iam.application.port.out.StepUpMetrics;
import com.horus.bap.iam.application.port.out.StepUpProofVerifier;
import com.horus.bap.iam.application.port.out.StepUpProofVerifier.Context;
import com.horus.bap.iam.application.port.out.StepUpProofVerifier.Prepared;
import com.horus.bap.iam.application.port.out.StepUpStore;
import com.horus.bap.iam.application.port.out.Transactions;
import com.horus.bap.iam.domain.model.StepUpAudit;
import com.horus.bap.iam.domain.model.StepUpAudit.Outcome;
import com.horus.bap.iam.domain.model.StepUpBinding;
import com.horus.bap.iam.domain.model.StepUpChallenge;
import com.horus.bap.iam.domain.model.StepUpDisplay;
import com.horus.bap.iam.domain.model.StepUpStatus;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.security.SecureRandom;
import java.time.Clock;
import java.time.Instant;
import java.util.Base64;
import java.util.function.Supplier;

/**
 * Issues, verifies and consumes customer step-up challenges (ADR-0010).
 *
 * <ul>
 *   <li>Starts are serialised per customer (advisory lock), so the rate limit and the lockout hold under parallel calls.</li>
 *   <li>The method never does network I/O inside a transaction or under a row lock: delivery runs after the commit, and the
 *       proof is checked before the row is locked; the locked step re-checks the state and applies the result.</li>
 *   <li>A failed check still changes state (an attempt used, a lock, a burned token) and writes its audit row, so the
 *       transaction commits first and the refusal is raised after it.</li>
 * </ul>
 */
public class StepUpService implements StepUpUseCase {

    static final String TOKEN_PREFIX = "sut_";
    static final String CHALLENGE_PREFIX = "sup_";

    private final StepUpStore store;
    private final StepUpJournal journal;
    private final StepUpProofVerifier verifier;
    private final StepUpHasher hasher;
    private final Transactions tx;
    private final StepUpPolicy policy;
    private final StepUpMetrics metrics;
    private final Clock clock;
    private final Supplier<String> ids;
    private final SecureRandom random = new SecureRandom();

    public StepUpService(StepUpStore store, StepUpJournal journal, StepUpProofVerifier verifier, StepUpHasher hasher,
                         Transactions tx, StepUpPolicy policy, StepUpMetrics metrics, Clock clock, Supplier<String> ids) {
        this.store = store;
        this.journal = journal;
        this.verifier = verifier;
        this.hasher = hasher;
        this.tx = tx;
        this.policy = policy;
        this.metrics = metrics;
        this.clock = clock;
        this.ids = ids;
    }

    @Override
    public void admit(Actor actor) {
        tx.inTransaction(() -> {
            store.lockParty(actor.tenantId(), actor.partyId());
            Instant now = clock.instant();
            if (lockedOut(actor, now)) {
                // One audit row and event per rate window; a caller who loops on starts only moves the counter (N1).
                if (journal.countSince(actor.tenantId(), actor.partyId(), Outcome.CUSTOMER_LOCKED, now.minus(policy.rateWindow())) == 0) {
                    journal.record(new StepUpAudit(actor.tenantId(), ids.get(), null, actor.partyId(), "STEP_UP_START", null,
                            Outcome.CUSTOMER_LOCKED, "LOCKED_CHALLENGES_IN_WINDOW", actor.client(), actor.correlationId(), now));
                } else {
                    metrics.refusedStartNotAudited();
                }
                return Result.refuse(423, "STEP_UP_CUSTOMER_LOCKED",
                        "Step-up is locked after too many wrong attempts. Contact the bank, or try again later.");
            }
            return Result.ok(null);
        }).get();
    }

    @Override
    public Challenge challenge(Actor actor, StepUpBinding binding, String method, StepUpDisplay display) {
        if (!policy.actions().contains(binding.action())) {
            throw new StepUpRefused(422, "STEP_UP_ACTION_UNSUPPORTED", "Step-up is not offered for action " + binding.action() + ".");
        }
        String chosen = method == null || method.isBlank() ? policy.methods().getFirst() : method;
        if (!policy.methods().contains(chosen)) {
            throw new StepUpRefused(422, "STEP_UP_METHOD_UNSUPPORTED", "Step-up method " + chosen + " is not offered.");
        }
        StepUpDisplay shown = shownFor(binding, display);
        Instant now = clock.instant();
        store.lockParty(actor.tenantId(), actor.partyId());
        if (lockedOut(actor, now)) {
            throw new StepUpRefused(423, "STEP_UP_CUSTOMER_LOCKED",
                    "Step-up is locked after too many wrong attempts. Contact the bank, or try again later.");
        }
        if (store.countIssuedSince(actor.tenantId(), actor.partyId(), now.minus(policy.rateWindow())) >= policy.maxChallengesPerWindow()) {
            throw new StepUpRefused(429, "STEP_UP_RATE_LIMITED", "Too many step-up requests. Wait a few minutes, then try again.");
        }
        String challengeId = CHALLENGE_PREFIX + ids.get();
        Context context = new Context(actor.tenantId(), actor.partyId(), challengeId, binding.action(), chosen,
                shown);
        Prepared prepared = verifier.prepare(context);
        StepUpChallenge c = StepUpChallenge.issue(actor.tenantId(), challengeId, actor.partyId(), binding.action(), chosen,
                hasher.hash(binding.canonical(challengeId)), prepared.storedState(), policy.maxAttempts(), now, now.plus(policy.challengeTtl()));
        store.insert(c);
        audit(actor, c, Outcome.ISSUED, null, now);
        tx.afterCommit(() -> verifier.deliver(context, prepared.deliveryPayload()));
        return new Challenge(challengeId, c.action(), chosen, c.status().name(), c.expiresAt(), c.attemptsRemaining(), prepared.methodData());
    }

    /**
     * For an action in {@code amountBoundActions} the amount and currency shown to the customer are the ones in the signed
     * facts: taken from them when the caller sent none, refused with 422 when they differ (S3).
     */
    private StepUpDisplay shownFor(StepUpBinding binding, StepUpDisplay display) {
        StepUpDisplay given = display == null ? StepUpDisplay.NONE : display;
        if (!policy.amountBoundActions().contains(binding.action())) {
            return given;
        }
        String currency = binding.facts().get(policy.currencyFact());
        String amount = binding.facts().get(policy.amountFact());
        Long minor = null;
        try {
            minor = amount == null ? null : Long.valueOf(amount);
        } catch (NumberFormatException e) {
            // handled below as a missing amount
        }
        if (currency == null || minor == null || minor <= 0) {
            throw new StepUpRefused(422, "STEP_UP_DISPLAY_MISMATCH",
                    "Step-up for " + binding.action() + " needs " + policy.currencyFact() + " and " + policy.amountFact() + " in the binding.");
        }
        if (given.amountMinor() != null && (!currency.equals(given.currency()) || !minor.equals(given.amountMinor()))) {
            throw new StepUpRefused(422, "STEP_UP_DISPLAY_MISMATCH", "The amount shown does not match the amount being approved.");
        }
        return new StepUpDisplay(currency, minor, given.payee());
    }

    private boolean lockedOut(Actor actor, Instant now) {
        return store.countLockedSince(actor.tenantId(), actor.partyId(), now.minus(policy.lockoutWindow())) >= policy.maxLockedChallenges();
    }

    @Override
    public Verified verify(Actor actor, String challengeId, String proof) {
        StepUpChallenge seen = store.find(actor.tenantId(), challengeId)
                .filter(found -> found.partyId().equals(actor.partyId()))
                .orElseThrow(() -> new StepUpRefused(404, "STEP_UP_NOT_FOUND", "No step-up " + challengeId + " for you."));
        StepUpRefused early = stateRefusal(seen);
        if (early != null) {
            throw early;
        }
        // The method may call out (SMS gateway, passkey check), so it runs before the lock; the locked step re-checks.
        boolean passed = !seen.expiredAt(clock.instant()) && proof != null && verifier.verify(seen.method(), proof, seen.verifierState());
        return tx.inTransaction(() -> apply(actor, challengeId, passed)).get();
    }

    private Result<Verified> apply(Actor actor, String challengeId, boolean passed) {
        Instant now = clock.instant();
        // Same order as a start (party lock, then row lock), so a lockout that expires sibling challenges cannot deadlock.
        store.lockParty(actor.tenantId(), actor.partyId());
        StepUpChallenge c = store.lock(actor.tenantId(), challengeId).orElseThrow();
        StepUpRefused refusal = stateRefusal(c);
        if (refusal != null) {
            return new Result<>(null, refusal);
        }
        if (c.expiredAt(now)) {
            store.update(c.expired());
            audit(actor, c, Outcome.EXPIRED, "CHALLENGE_EXPIRED", now);
            return Result.refuse(422, "STEP_UP_EXPIRED", "This step-up has expired. Start a new one.");
        }
        if (!passed) {
            StepUpChallenge failed = c.failedAttempt();
            store.update(failed);
            if (failed.status() == StepUpStatus.LOCKED) {
                audit(actor, c, Outcome.LOCKED, "ATTEMPTS_EXHAUSTED", now);
                if (lockedOut(actor, now)) {
                    // The customer is now locked out: no other open challenge may still be answered (S2).
                    store.expirePending(actor.tenantId(), actor.partyId());
                }
                return Result.refuse(422, "STEP_UP_LOCKED", "Too many wrong attempts. Start a new step-up.");
            }
            audit(actor, c, Outcome.VERIFY_FAILED, "PROOF_INVALID", now);
            return Result.refuse(422, "STEP_UP_PROOF_INVALID", "That did not match. Attempts left: " + failed.attemptsRemaining() + ".");
        }
        String token = newToken();
        StepUpChallenge ok = c.verified(StepUpBinding.sha256(token), now, now.plus(policy.tokenTtl()));
        store.update(ok);
        audit(actor, c, Outcome.VERIFIED, null, now);
        return Result.ok(new Verified(challengeId, ok.status().name(), token, ok.method(), ok.tokenExpiresAt()));
    }

    private static StepUpRefused stateRefusal(StepUpChallenge c) {
        return switch (c.status()) {
            case PENDING -> null;
            case VERIFIED, CONSUMED, REVOKED -> new StepUpRefused(409, "STEP_UP_ALREADY_VERIFIED", "This step-up was already verified. Start a new one.");
            case LOCKED -> new StepUpRefused(422, "STEP_UP_LOCKED", "Too many wrong attempts. Start a new step-up.");
            case EXPIRED -> new StepUpRefused(422, "STEP_UP_EXPIRED", "This step-up has expired. Start a new one.");
        };
    }

    @Override
    public Consumed consume(Actor actor, String stepUpToken, StepUpBinding binding, String idempotencyKey) {
        return tx.inTransaction(() -> consumeLocked(actor, stepUpToken, binding, idempotencyKey)).get();
    }

    private Result<Consumed> consumeLocked(Actor actor, String stepUpToken, StepUpBinding binding, String key) {
        Instant now = clock.instant();
        StepUpChallenge c = stepUpToken == null || !stepUpToken.startsWith(TOKEN_PREFIX) ? null
                : store.lockByTokenHash(actor.tenantId(), StepUpBinding.sha256(stepUpToken)).orElse(null);
        if (c == null) {
            journal.record(new StepUpAudit(actor.tenantId(), ids.get(), null, actor.partyId(), binding.action(), null,
                    Outcome.CONSUME_REFUSED, "TOKEN_UNKNOWN", actor.client(), actor.correlationId(), now));
            return invalid();
        }
        String reason = refusal(c, actor, binding, key, now);
        if (reason == null && c.status() == StepUpStatus.CONSUMED) {
            // A replay of the same use with the same key answers as the first time; the acting service treats the ref as single-use.
            return Result.ok(new Consumed(c.challengeId(), c.method(), c.verifiedAt()));
        }
        if (reason != null) {
            if (c.status() == StepUpStatus.VERIFIED) {
                store.update(c.revoked());
            }
            audit(actor, c, Outcome.CONSUME_REFUSED, reason, now);
            return invalid();
        }
        store.update(c.consumed(key, now));
        audit(actor, c, Outcome.CONSUMED, null, now);
        return Result.ok(new Consumed(c.challengeId(), c.method(), c.verifiedAt()));
    }

    /** The reason a use is refused, or null when it may go ahead (or is a same-key replay of a done use). */
    private String refusal(StepUpChallenge c, Actor actor, StepUpBinding binding, String key, Instant now) {
        if (!c.partyId().equals(actor.partyId())) {
            return "PARTY_MISMATCH";
        }
        if (!c.action().equals(binding.action())) {
            return "ACTION_MISMATCH";
        }
        if (!sameHash(c.bindingHash(), hasher.hash(binding.canonical(c.challengeId())))) {
            return "BINDING_MISMATCH";
        }
        if (c.status() == StepUpStatus.CONSUMED) {
            return c.consumeKey() != null && c.consumeKey().equals(key) ? null : "ALREADY_CONSUMED";
        }
        if (c.status() != StepUpStatus.VERIFIED) {
            return "NOT_VERIFIED_" + c.status().name();
        }
        if (!c.tokenValidAt(now)) {
            return "TOKEN_EXPIRED";
        }
        return null;
    }

    @Override
    public String requestFingerprint(String text) {
        return hasher.hash(text);
    }

    private static boolean sameHash(String a, String b) {
        return MessageDigest.isEqual(a.getBytes(StandardCharsets.US_ASCII), b.getBytes(StandardCharsets.US_ASCII));
    }

    private Result<Consumed> invalid() {
        return Result.refuse(422, "STEP_UP_INVALID", "The step-up is not valid for this request. Start a new step-up.");
    }

    private void audit(Actor actor, StepUpChallenge c, Outcome outcome, String reason, Instant now) {
        journal.record(new StepUpAudit(actor.tenantId(), ids.get(), c.challengeId(), c.partyId(), c.action(), c.method(),
                outcome, reason, actor.client(), actor.correlationId(), now));
    }

    private String newToken() {
        byte[] bytes = new byte[32];
        random.nextBytes(bytes);
        return TOKEN_PREFIX + Base64.getUrlEncoder().withoutPadding().encodeToString(bytes);
    }

    /** The answer of a transaction: a value, or a refusal raised once the transaction has committed. */
    private record Result<T>(T value, StepUpRefused refusal) {
        static <T> Result<T> ok(T value) {
            return new Result<>(value, null);
        }

        static <T> Result<T> refuse(int status, String code, String message) {
            return new Result<>(null, new StepUpRefused(status, code, message));
        }

        T get() {
            if (refusal != null) {
                throw refusal;
            }
            return value;
        }
    }
}
