package com.horus.bap.coreacl.application.service;

import com.horus.bap.commons.web.Idempotency;
import com.horus.bap.commons.web.ProblemException;
import com.horus.bap.coreacl.application.port.in.CoreUseCase;
import com.horus.bap.coreacl.application.port.out.AnswerStore;
import com.horus.bap.coreacl.application.port.out.CoreBackend;
import com.horus.bap.coreacl.application.port.out.CoreBackend.AccountUnknown;
import com.horus.bap.coreacl.application.port.out.CoreBackend.CoreTimeout;
import com.horus.bap.coreacl.application.port.out.CoreBackend.CoreUnavailable;
import com.horus.bap.coreacl.application.port.out.CoreBackend.HoldUnknown;
import com.horus.bap.coreacl.application.port.out.CoreBackend.NotReleasable;
import com.horus.bap.coreacl.application.port.out.CoreBackend.PlaceOutcome;
import com.horus.bap.coreacl.application.port.out.CoreBackend.Placed;
import com.horus.bap.coreacl.application.port.out.CoreBackend.Refused;
import com.horus.bap.coreacl.application.port.out.CoreBackend.ReleaseOutcome;
import com.horus.bap.coreacl.application.port.out.CoreBackend.Released;
import com.horus.bap.coreacl.application.port.out.MessageLog;
import com.horus.bap.coreacl.domain.model.CoreAccount;
import com.horus.bap.coreacl.domain.model.CoreBiller;
import com.horus.bap.coreacl.domain.model.CoreBillerFigures;
import com.horus.bap.coreacl.domain.model.CoreCapabilities;
import com.horus.bap.coreacl.domain.model.Hold;
import com.horus.bap.coreacl.domain.model.HoldStatus;
import com.horus.bap.coreacl.application.port.out.CoreBackend.LienAccountUnknown;
import com.horus.bap.coreacl.application.port.out.CoreBackend.LienNotReleasable;
import com.horus.bap.coreacl.application.port.out.CoreBackend.LienPlaceOutcome;
import com.horus.bap.coreacl.application.port.out.CoreBackend.LienPlaced;
import com.horus.bap.coreacl.application.port.out.CoreBackend.LienRefused;
import com.horus.bap.coreacl.application.port.out.CoreBackend.LienReleaseOutcome;
import com.horus.bap.coreacl.application.port.out.CoreBackend.LienReleased;
import com.horus.bap.coreacl.application.port.out.CoreBackend.LienUnknown;
import com.horus.bap.coreacl.application.port.out.CoreBackend.RestrictionNotMet;
import com.horus.bap.coreacl.domain.model.Lien;
import com.horus.bap.coreacl.domain.model.PlaceHold;
import com.horus.bap.coreacl.domain.model.PlaceLien;
import com.horus.bap.coreacl.domain.model.ReleaseRestriction;
import com.horus.bap.coreacl.domain.model.CoreEntry;
import com.horus.bap.coreacl.domain.model.EntryPage;
import java.nio.charset.StandardCharsets;
import java.time.Instant;
import java.time.LocalDate;
import java.util.Base64;
import java.util.List;
import java.util.Optional;
import java.util.function.Supplier;
import org.springframework.transaction.support.TransactionTemplate;

/**
 * The {@code core-acl} use cases (D-080, payment flow design 7.7). Every call is written to the message log and committed
 * before it goes to the core, and the core is called outside any transaction (T-07). After a timeout, a call with the
 * same key never places a second hold blind: it resends only to a core with native idempotency, otherwise it looks the
 * hold up by reference first.
 */
public final class CoreService implements CoreUseCase {

    static final String PLACE = "placeCoreHold";
    static final String RELEASE = "releaseCoreHold";
    static final String PLACE_LIEN = "placeCoreLien";
    static final String RELEASE_LIEN = "releaseCoreLien";

    private final CoreBackend backend;
    private final MessageLog log;
    private final AnswerStore answers;
    private final TransactionTemplate tx;

    public CoreService(CoreBackend backend, MessageLog log, AnswerStore answers, TransactionTemplate tx) {
        this.backend = backend;
        this.log = log;
        this.answers = answers;
        this.tx = tx;
    }

    /** The stored answer of a place or release: the hold, or the core's refusal. */
    public record StoredAnswer(Hold hold, String code, String detail) {
    }

    @Override
    public CoreAccount account(String tenantId, String accountId) {
        return guarded(() -> backend.account(tenantId, accountId))
                .orElseThrow(() -> ProblemException.notFound("CORE_ACCOUNT_NOT_FOUND", "No core account " + accountId + "."));
    }

    @Override
    public List<CoreBiller> billers(String tenantId) {
        return guarded(() -> backend.billers(tenantId));
    }

    @Override
    public CoreBillerFigures billerFigures(String tenantId, String billerCode, String reference) {
        return guarded(() -> backend.billerFigures(tenantId, billerCode, reference)).orElseThrow(
                () -> ProblemException.notFound("CORE_BILLER_REFERENCE_NOT_FOUND", "The processor does not know this reference."));
    }

    @Override
    public List<Hold> findHolds(String tenantId, String reference, int limit) {
        return guarded(() -> backend.findHolds(tenantId, reference, limit));
    }

    @Override
    public EntryPage entries(String tenantId, String accountId, String customerId, LocalDate from, LocalDate to, String reference,
                             String cursor, int limit) {
        CoreAccount owner = account(tenantId, accountId);
        if (customerId != null && !customerId.equals(owner.customerId())) {
            throw ProblemException.notFound("CORE_ACCOUNT_NOT_FOUND", "No core account " + accountId + ".");
        }
        String scope = accountId + "|" + from + "|" + to + "|" + reference;
        Instant afterAt = null;
        String afterId = null;
        if (cursor != null && !cursor.isBlank()) {
            try {
                String[] p = new String(Base64.getUrlDecoder().decode(cursor), StandardCharsets.UTF_8).split("\\|", 3);
                if (p.length != 3 || !p[0].equals(Integer.toHexString(scope.hashCode()))) {
                    throw new IllegalArgumentException();
                }
                afterAt = Instant.parse(p[1]);
                afterId = p[2];
            } catch (RuntimeException e) {
                throw ProblemException.validation("cursor", "is not a cursor of this account and filter");
            }
        }
        final Instant at = afterAt;
        final String id = afterId;
        return guarded(() -> backend.entries(tenantId, accountId, from, to, reference, at, id, limit))
                .orElseThrow(() -> ProblemException.notFound("CORE_ACCOUNT_NOT_FOUND", "No core account " + accountId + "."));
    }

    /** The cursor the controller hands out: scope hash, then the last entry of the page. */
    public static String cursorFor(String accountId, LocalDate from, LocalDate to, String reference, CoreEntry last) {
        String scope = accountId + "|" + from + "|" + to + "|" + reference;
        String raw = Integer.toHexString(scope.hashCode()) + "|" + last.postedAt() + "|" + last.entryId();
        return Base64.getUrlEncoder().withoutPadding().encodeToString(raw.getBytes(StandardCharsets.UTF_8));
    }

    // ---- place ----------------------------------------------------------------------------------------------------

    @Override
    public HoldAnswer place(String tenantId, String key, PlaceHold request) {
        Optional<AnswerStore.Stored<StoredAnswer>> stored =
                answers.claim(tenantId, PLACE, key, Idempotency.hash(request.toString()), StoredAnswer.class);
        if (stored.isPresent()) {
            return replay(stored.get().answer());
        }
        try {
            return log.outcomeUnknown(tenantId, key) ? reconcile(tenantId, key, request) : send(tenantId, key, request, "PLACE");
        } catch (RuntimeException e) {
            answers.abandon(tenantId, PLACE, key); // no-op once the answer is stored
            throw e;
        }
    }

    private HoldAnswer send(String tenantId, String key, PlaceHold request, String kind) {
        tx.executeWithoutResult(s -> log.append(tenantId, request.reference(), key, kind,
                request.accountId() + " " + request.amount().minorUnits() + " " + request.amount().currency()));
        PlaceOutcome outcome;
        try {
            outcome = backend.place(tenantId, key, request);
        } catch (CoreUnavailable e) {
            tx.executeWithoutResult(s -> log.append(tenantId, request.reference(), key, "NOT_SENT", e.getMessage()));
            throw unavailable();
        } catch (CoreTimeout e) {
            tx.executeWithoutResult(s -> log.append(tenantId, request.reference(), key, "UNCONFIRMED", e.getMessage()));
            throw timeout();
        }
        return switch (outcome) {
            case Placed p -> {
                tx.executeWithoutResult(s -> {
                    log.append(tenantId, request.reference(), key, "PLACED", p.hold().holdId());
                    answers.complete(tenantId, PLACE, key, 201, new StoredAnswer(p.hold(), null, null));
                });
                yield new HoldAnswer(201, p.hold(), false);
            }
            case Refused r -> {
                tx.executeWithoutResult(s -> {
                    log.append(tenantId, request.reference(), key, "REFUSED", r.code());
                    answers.complete(tenantId, PLACE, key, 422, new StoredAnswer(null, r.code(), r.detail()));
                });
                throw refusal(r.code(), r.detail());
            }
            case AccountUnknown u -> throw ProblemException.notFound("CORE_ACCOUNT_NOT_FOUND", "No core account " + request.accountId() + ".");
        };
    }

    /** The key was sent before and its outcome was not stored: find out before anything is placed again. */
    private HoldAnswer reconcile(String tenantId, String key, PlaceHold request) {
        CoreCapabilities caps = backend.capabilities(tenantId);
        if (caps.nativeIdempotency()) {
            HoldAnswer answer = send(tenantId, key, request, "RESEND"); // the core answers the first call's hold
            return new HoldAnswer(answer.status() == 201 ? 200 : answer.status(), answer.hold(), true);
        }
        if (!caps.holdQuery()) {
            throw new ProblemException(504, "CORE_TIMEOUT", "Core timeout",
                    "The earlier call's outcome is not known and this core can neither deduplicate nor be queried; send it to repair.");
        }
        Optional<Hold> earlier = guarded(() -> backend.findHolds(tenantId, request.reference(), 20)).stream()
                .filter(h -> sameRequest(h, key, request))
                .findFirst();
        if (earlier.isPresent()) {
            Hold hold = earlier.get();
            tx.executeWithoutResult(s -> {
                log.append(tenantId, request.reference(), key, "RECONCILED", hold.holdId());
                answers.complete(tenantId, PLACE, key, 201, new StoredAnswer(hold, null, null));
            });
            return new HoldAnswer(200, hold, true);
        }
        return send(tenantId, key, request, "PLACE"); // the core never had it: placing now is the first placement
    }

    /**
     * The hold this request placed. A core that stores our key is matched on it; an old core that does not is matched on
     * reference, account and amount, and only on a hold that still earmarks or has been consumed (review of #273, N2).
     */
    static boolean sameRequest(Hold h, String key, PlaceHold request) {
        if (h.requestKey() != null) {
            return key.equals(h.requestKey());
        }
        return request.reference().equals(h.reference()) && request.accountId().equals(h.accountId())
                && request.amount().currency().equals(h.amount().currency())
                && request.amount().compareTo(h.amount()) == 0 && h.status() != HoldStatus.RELEASED;
    }

    private static HoldAnswer replay(StoredAnswer a) {
        if (a.hold() == null) {
            throw refusal(a.code(), a.detail());
        }
        return new HoldAnswer(200, a.hold(), true);
    }

    // ---- release ----------------------------------------------------------------------------------------------------

    @Override
    public HoldAnswer release(String tenantId, String key, String holdId) {
        Optional<AnswerStore.Stored<StoredAnswer>> stored =
                answers.claim(tenantId, RELEASE, key, Idempotency.hash(holdId), StoredAnswer.class);
        if (stored.isPresent()) {
            return new HoldAnswer(200, stored.get().answer().hold(), true);
        }
        try {
            tx.executeWithoutResult(s -> log.append(tenantId, null, key, "RELEASE", holdId));
            ReleaseOutcome outcome = guarded(() -> backend.release(tenantId, holdId)); // a release is safe to resend
            return switch (outcome) {
                case Released r -> {
                    tx.executeWithoutResult(s -> {
                        log.append(tenantId, r.hold().reference(), key, r.alreadyReleased() ? "ALREADY_RELEASED" : "RELEASED", holdId);
                        answers.complete(tenantId, RELEASE, key, 200, new StoredAnswer(r.hold(), null, null));
                    });
                    yield new HoldAnswer(200, r.hold(), false);
                }
                case NotReleasable n -> throw ProblemException.conflict("CORE_HOLD_STATE_CONFLICT",
                        "The hold is " + n.hold().status() + ": the money has moved or the earmark has lapsed. Do not treat the payment as failed.");
                case HoldUnknown u -> throw ProblemException.notFound("CORE_HOLD_NOT_FOUND", "No hold " + holdId + ".");
            };
        } catch (RuntimeException e) {
            answers.abandon(tenantId, RELEASE, key);
            throw e;
        }
    }

    // ---- liens -----------------------------------------------------------------------------------------------------

    /** The stored answer of a lien place or release: the lien, or the core's refusal. */
    public record StoredLienAnswer(Lien lien, String code, String detail) {
    }

    @Override
    public List<Lien> findLiens(String tenantId, String accountId, String reference, int limit) {
        return guarded(() -> backend.findLiens(tenantId, accountId, reference, limit));
    }

    @Override
    public LienAnswer placeLien(String tenantId, String principal, String key, PlaceLien request) {
        Optional<AnswerStore.Stored<StoredLienAnswer>> stored =
                answers.claim(tenantId, PLACE_LIEN, key, Idempotency.hash(request.toString()), StoredLienAnswer.class);
        if (stored.isPresent()) {
            StoredLienAnswer a = stored.get().answer();
            if (a.lien() == null) {
                throw ProblemException.unprocessable(a.code(), "The core refused the lien", a.detail());
            }
            return new LienAnswer(200, a.lien(), true);
        }
        try {
            tx.executeWithoutResult(s -> log.append(tenantId, request.reference(), key, "LIEN_PLACE",
                    request.accountId() + " " + request.amount().minorUnits() + " " + request.amount().currency() + " by " + principal));
            LienPlaceOutcome outcome = guarded(() -> backend.placeLien(tenantId, key, request));
            return switch (outcome) {
                case LienPlaced p -> {
                    tx.executeWithoutResult(s -> {
                        log.append(tenantId, request.reference(), key, "LIEN_PLACED", p.lien().lienId());
                        answers.complete(tenantId, PLACE_LIEN, key, 201, new StoredLienAnswer(p.lien(), null, null));
                    });
                    yield new LienAnswer(201, p.lien(), false);
                }
                case LienRefused r -> {
                    tx.executeWithoutResult(s -> {
                        log.append(tenantId, request.reference(), key, "LIEN_REFUSED", r.code());
                        answers.complete(tenantId, PLACE_LIEN, key, 422, new StoredLienAnswer(null, r.code(), r.detail()));
                    });
                    throw ProblemException.unprocessable(r.code(), "The core refused the lien", r.detail());
                }
                case LienAccountUnknown u ->
                        throw ProblemException.notFound("CORE_ACCOUNT_NOT_FOUND", "No core account " + request.accountId() + ".");
            };
        } catch (RuntimeException e) {
            answers.abandon(tenantId, PLACE_LIEN, key);
            throw e;
        }
    }

    @Override
    public LienAnswer releaseLien(String tenantId, String principal, String key, String lienId, ReleaseRestriction satisfied) {
        Optional<AnswerStore.Stored<StoredLienAnswer>> stored =
                answers.claim(tenantId, RELEASE_LIEN, key, Idempotency.hash(lienId + ":" + satisfied), StoredLienAnswer.class);
        if (stored.isPresent()) {
            return new LienAnswer(200, stored.get().answer().lien(), true);
        }
        try {
            tx.executeWithoutResult(s -> log.append(tenantId, null, key, "LIEN_RELEASE", lienId + " " + satisfied + " by " + principal));
            LienReleaseOutcome outcome = guarded(() -> backend.releaseLien(tenantId, lienId, satisfied));
            return switch (outcome) {
                case LienReleased r -> {
                    tx.executeWithoutResult(s -> {
                        log.append(tenantId, r.lien().reference(), key, r.alreadyReleased() ? "LIEN_ALREADY_RELEASED" : "LIEN_RELEASED", lienId);
                        answers.complete(tenantId, RELEASE_LIEN, key, 200, new StoredLienAnswer(r.lien(), null, null));
                    });
                    yield new LienAnswer(200, r.lien(), false);
                }
                case RestrictionNotMet n -> throw ProblemException.unprocessable("CORE_LIEN_RESTRICTION_NOT_MET",
                        "The release restriction is not met",
                        "This lien is released only under " + n.lien().releaseRestriction() + ".");
                case LienNotReleasable n -> throw ProblemException.conflict("CORE_LIEN_STATE_CONFLICT",
                        "The lien is " + n.lien().status() + " and cannot be released.");
                case LienUnknown u -> throw ProblemException.notFound("CORE_LIEN_NOT_FOUND", "No lien " + lienId + ".");
            };
        } catch (RuntimeException e) {
            answers.abandon(tenantId, RELEASE_LIEN, key);
            throw e;
        }
    }

    // ---- errors ----------------------------------------------------------------------------------------------------

    private static <T> T guarded(Supplier<T> call) {
        try {
            return call.get();
        } catch (CoreUnavailable e) {
            throw unavailable();
        } catch (CoreTimeout e) {
            throw timeout();
        }
    }

    private static ProblemException refusal(String code, String detail) {
        return ProblemException.unprocessable(code, "The core refused the hold", detail);
    }

    private static ProblemException unavailable() {
        return ProblemException.unavailable("CORE_UNAVAILABLE", "The core is not reachable; nothing was sent. Retry with the same key.");
    }

    private static ProblemException timeout() {
        return new ProblemException(504, "CORE_TIMEOUT", "Core timeout",
                "The core did not answer in time; the outcome is not known. Query by reference before any retry.");
    }
}
