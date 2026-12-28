package com.horus.bap.paymenthubacl.application.service;

import com.horus.bap.commons.web.Idempotency;
import com.horus.bap.commons.web.ProblemBody;
import com.horus.bap.commons.web.ProblemException;
import com.horus.bap.paymenthubacl.application.port.in.HubInbound;
import com.horus.bap.paymenthubacl.application.port.in.PaymentHubUseCase;
import com.horus.bap.paymenthubacl.application.port.out.AnswerStore;
import com.horus.bap.paymenthubacl.application.port.out.HubEvents;
import com.horus.bap.paymenthubacl.application.port.out.MessageLog;
import com.horus.bap.paymenthubacl.application.port.out.PaymentHubBackend;
import com.horus.bap.paymenthubacl.application.port.out.PaymentHubBackend.Acknowledged;
import com.horus.bap.paymenthubacl.application.port.out.PaymentHubBackend.Availability;
import com.horus.bap.paymenthubacl.application.port.out.PaymentHubBackend.FxNotSupported;
import com.horus.bap.paymenthubacl.application.port.out.PaymentHubBackend.FxPairNotSupported;
import com.horus.bap.paymenthubacl.application.port.out.PaymentHubBackend.FxQuote;
import com.horus.bap.paymenthubacl.application.port.out.PaymentHubBackend.FxQuoteOutcome;
import com.horus.bap.paymenthubacl.application.port.out.PaymentHubBackend.FxQuoteQuery;
import com.horus.bap.paymenthubacl.application.port.out.PaymentHubBackend.FxQuoteRefused;
import com.horus.bap.paymenthubacl.application.port.out.PaymentHubBackend.FxQuoted;
import com.horus.bap.paymenthubacl.application.port.out.PaymentHubBackend.HubOrderStatus;
import com.horus.bap.paymenthubacl.application.port.out.PaymentHubBackend.HubTimeout;
import com.horus.bap.paymenthubacl.application.port.out.PaymentHubBackend.HubUnavailable;
import com.horus.bap.paymenthubacl.application.port.out.PaymentHubBackend.OrderUnknown;
import com.horus.bap.paymenthubacl.application.port.out.PaymentHubBackend.ProxyNotFound;
import com.horus.bap.paymenthubacl.application.port.out.PaymentHubBackend.ProxyQuery;
import com.horus.bap.paymenthubacl.application.port.out.PaymentHubBackend.ProxyRateLimited;
import com.horus.bap.paymenthubacl.application.port.out.PaymentHubBackend.ProxyResolved;
import com.horus.bap.paymenthubacl.application.port.out.PaymentHubBackend.AlreadyRegistered;
import com.horus.bap.paymenthubacl.application.port.out.PaymentHubBackend.NotOwned;
import com.horus.bap.paymenthubacl.application.port.out.PaymentHubBackend.ProxyRegistration;
import com.horus.bap.paymenthubacl.application.port.out.PaymentHubBackend.ProxyRegistrationRequest;
import com.horus.bap.paymenthubacl.application.port.out.PaymentHubBackend.Registered;
import com.horus.bap.paymenthubacl.application.port.out.PaymentHubBackend.RegisteredAtOtherBank;
import com.horus.bap.paymenthubacl.application.port.out.PaymentHubBackend.RegistrationNotFound;
import com.horus.bap.paymenthubacl.application.port.out.PaymentHubBackend.RegistrationOutcome;
import com.horus.bap.paymenthubacl.application.port.out.PaymentHubBackend.RemovalOutcome;
import com.horus.bap.paymenthubacl.application.port.out.PaymentHubBackend.Removed;
import com.horus.bap.paymenthubacl.application.port.out.PaymentHubBackend.RecallAlreadyOpen;
import com.horus.bap.paymenthubacl.application.port.out.PaymentHubBackend.RecallNotAllowed;
import com.horus.bap.paymenthubacl.application.port.out.PaymentHubBackend.RecallOutcome;
import com.horus.bap.paymenthubacl.application.port.out.PaymentHubBackend.RecallRequest;
import com.horus.bap.paymenthubacl.application.port.out.PaymentHubBackend.RecallRequested;
import com.horus.bap.paymenthubacl.application.port.out.PaymentHubBackend.Rejected;
import com.horus.bap.paymenthubacl.application.port.out.PaymentHubBackend.SubmitOutcome;
import com.horus.bap.paymenthubacl.application.port.out.PaymentHubBackend.TimedOut;
import com.horus.bap.paymenthubacl.application.port.out.PaymentHubBackend.Unavailable;
import com.horus.bap.paymenthubacl.domain.model.CreditAdvice;
import com.horus.bap.paymenthubacl.domain.model.HubMessage;
import com.horus.bap.commons.money.Money;
import com.horus.bap.paymenthubacl.application.port.out.PaymentHubBackend.MandateDone;
import com.horus.bap.paymenthubacl.application.port.out.PaymentHubBackend.MandateLimitInvalid;
import com.horus.bap.paymenthubacl.application.port.out.PaymentHubBackend.MandateStepUpRequired;
import com.horus.bap.paymenthubacl.application.port.out.PaymentHubBackend.MandateOutcome;
import com.horus.bap.paymenthubacl.application.port.out.PaymentHubBackend.MandateRequestLapsed;
import com.horus.bap.paymenthubacl.application.port.out.PaymentHubBackend.MandateStateConflict;
import com.horus.bap.paymenthubacl.application.port.out.PaymentHubBackend.MandateUnknown;
import com.horus.bap.paymenthubacl.domain.model.Mandate;
import com.horus.bap.paymenthubacl.domain.model.MandateNotice;
import com.horus.bap.paymenthubacl.domain.model.HubStatus;
import com.horus.bap.paymenthubacl.application.port.out.MessageLog.DueOrder;
import com.horus.bap.paymenthubacl.domain.model.PaymentInstruction;
import com.horus.bap.paymenthubacl.domain.model.PollSchedule;
import com.horus.bap.paymenthubacl.domain.model.ReasonCodes;
import com.horus.bap.paymenthubacl.domain.model.RecallAnswer;
import com.horus.bap.paymenthubacl.domain.model.RecallView;
import com.horus.bap.paymenthubacl.domain.model.Submission;
import com.horus.bap.paymenthubacl.domain.model.SubmissionState;
import com.horus.bap.paymenthubacl.domain.model.TrackingStep;
import com.horus.bap.paymenthubacl.domain.model.TrackingUpdate;
import com.horus.bap.paymenthubacl.domain.model.TrackingVisibility;
import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.function.Supplier;
import org.springframework.transaction.support.TransactionTemplate;

/**
 * The {@code payment-hub-acl} use cases (payment flow design 6 and 7, D-082, D-083).
 *
 * <p>Submit: claim the key, write the submission to the message log and commit, call the backend outside any transaction
 * (T-07), then record the answer in a second transaction. A {@code 504} leaves the submission {@code UNCONFIRMED}; a later
 * call with the same key never resubmits: it asks the hub for the order first. Every hub status the ACL learns, from the
 * acknowledgement, a push, a poll or the query of a reconciliation, goes through the inbox once and becomes one event.
 */
public final class PaymentHubService implements PaymentHubUseCase, HubInbound {

    static final String SUBMIT = "submitPaymentOrder";
    static final String RECALL = "requestPaymentRecall";
    static final String REGISTER_PROXY = "registerProxy";
    static final String REMOVE_PROXY = "removeProxyRegistration";
    static final String APPROVE_MANDATE = "approveMandate";
    static final String APPLY_ACCOUNT_STATE = "applyAccountState";
    static final String SET_MANDATE_LIMIT = "setMandateLimit";
    static final String REJECT_MANDATE = "rejectMandate";
    static final String CANCEL_MANDATE = "cancelMandate";

    private final TrackingVisibility trackingVisibility;
    private final PaymentHubBackend backend;
    private final MessageLog log;
    private final HubEvents events;
    private final AnswerStore answers;
    private final TransactionTemplate tx;
    private final Clock clock;
    private final Supplier<String> recallIds;
    private final PollSchedule poll;
    private final Duration validUntilGrace;

    public PaymentHubService(PaymentHubBackend backend, MessageLog log, HubEvents events, AnswerStore answers,
                             TransactionTemplate tx, Clock clock, Supplier<String> recallIds, PollSchedule poll,
                             Duration validUntilGrace) {
        this(backend, log, events, answers, tx, clock, recallIds, poll, validUntilGrace, TrackingVisibility.defaults());
    }

    /** {@code trackingVisibility}: the allowlist that maps a hub tracking step to what a customer may see (D-137). */
    public PaymentHubService(PaymentHubBackend backend, MessageLog log, HubEvents events, AnswerStore answers,
                             TransactionTemplate tx, Clock clock, Supplier<String> recallIds, PollSchedule poll,
                             Duration validUntilGrace, TrackingVisibility trackingVisibility) {
        this.trackingVisibility = trackingVisibility;
        this.backend = backend;
        this.log = log;
        this.events = events;
        this.answers = answers;
        this.tx = tx;
        this.clock = clock;
        this.recallIds = recallIds;
        this.poll = poll;
        this.validUntilGrace = validUntilGrace;
    }

    // ---- submit -------------------------------------------------------------------------------------------------

    @Override
    public SubmitAnswer submit(String tenantId, String key, PaymentInstruction instruction, String correlationId) {
        if (!key.equals(instruction.paymentId())) {
            throw new ProblemException(400, "VALIDATION_FAILED", "Validation failed", "Idempotency-Key must equal paymentId.",
                    List.of(new ProblemBody.Violation("Idempotency-Key", "MISMATCH", "must equal paymentId")));
        }
        if (instruction.overseas() && instruction.fxQuoteId() == null) {
            // An overseas order converts currency at a firm rate and passes the corridor cap, both fixed by a quote (D-132, #352).
            throw ProblemException.unprocessable("FX_QUOTE_REQUIRED", "FX quote required", fxQuoteDetail("FX_QUOTE_REQUIRED"));
        }
        String hash = Idempotency.hash(instruction.toString());
        Optional<AnswerStore.Stored<SubmitAnswer>> stored = answers.claim(tenantId, SUBMIT, key, hash, SubmitAnswer.class);
        if (stored.isPresent()) {
            SubmitAnswer first = stored.get().answer();
            return new SubmitAnswer(first.status(), first.ack(), first.refusal(), true);
        }
        try {
            return submitClaimed(tenantId, key, instruction, hash, correlationId);
        } catch (RuntimeException e) {
            answers.abandon(tenantId, SUBMIT, key); // no-op once the answer is stored
            throw e;
        }
    }

    private SubmitAnswer submitClaimed(String tenantId, String key, PaymentInstruction in, String hash, String correlationId) {
        Optional<Submission> earlier = log.findByPaymentId(tenantId, in.paymentId());
        if (earlier.isPresent()) {
            Submission prev = earlier.get();
            if (!prev.requestHash().equals(hash)) {
                throw ProblemException.unprocessable("IDEMPOTENCY_KEY_REUSE_MISMATCH", "Idempotency key reused",
                        "This Idempotency-Key was used with a different request. Use a new key for a new request.");
            }
            if (prev.state() != SubmissionState.NOT_SENT) {
                return reconcile(prev, key); // the hub may hold it: ask, never resubmit
            }
        }
        if (in.expiredAt(clock.instant())) {
            return refuseValidUntil(tenantId, key, in, hash, correlationId, earlier.isEmpty());
        }
        Boolean fresh = tx.execute(s -> {
            if (earlier.isEmpty()) {
                if (!insertOrRefuse(tenantId, in, hash, SubmissionState.SUBMITTING, correlationId)) {
                    return false;
                }
            } else {
                log.updateState(tenantId, in.paymentId(), SubmissionState.SUBMITTING, null, null);
            }
            log.append(tenantId, in.paymentId(), in.uetr(), "SUBMIT", in.serviceLevel() + " validUntil=" + in.validUntil());
            return true;
        });
        if (!Boolean.TRUE.equals(fresh)) {
            SubmitAnswer answer = refused(new HubRefusal("HUB_REJECTED", "The hub refused the payment",
                    "This end-to-end id was already submitted for another payment.", "DUPLICATE_PAYMENT", "AM05", null));
            answers.complete(tenantId, SUBMIT, key, 422, answer);
            return answer;
        }
        // Checked again right before the call: a pool wait or a pause since the first check must not forward it late (S1).
        if (in.expiredAt(clock.instant())) {
            return refuseValidUntil(tenantId, key, in, hash, correlationId, false);
        }
        SubmitOutcome outcome = call(tenantId, in);
        return switch (outcome) {
            case Acknowledged a -> acknowledged(tenantId, key, in.paymentId(), in.endToEndId(), in.uetr(), in.holdReference(), a);
            case Rejected r -> {
                String canonical = ReasonCodes.canonical(r.isoReasonCode());
                SubmitAnswer answer = refused(new HubRefusal("HUB_REJECTED", "The hub refused the payment",
                        "The hub refused the payment: " + canonical + ".", canonical, r.isoReasonCode(), r.hubReference()));
                // The hub's final refusal is kept first; then the answer to the key.
                tx.executeWithoutResult(s -> {
                    log.updateState(tenantId, in.paymentId(), SubmissionState.REJECTED, r.hubReference(), null);
                    log.append(tenantId, in.paymentId(), in.uetr(), "REJECTED", r.isoReasonCode());
                });
                tx.executeWithoutResult(s -> answers.complete(tenantId, SUBMIT, key, 422, answer));
                yield answer;
            }
            case FxQuoteRefused f -> {
                // The hub refused the firm quote the submission names (#352): a final 422 with a HORUS code and no ISO code.
                SubmitAnswer answer = refused(new HubRefusal(f.code(), "FX quote refused", fxQuoteDetail(f.code()), null, null, null));
                // The hub's final refusal is kept first; then the answer to the key.
                tx.executeWithoutResult(s -> {
                    log.updateState(tenantId, in.paymentId(), SubmissionState.REJECTED, null, null);
                    log.append(tenantId, in.paymentId(), in.uetr(), "REJECTED", f.code());
                });
                tx.executeWithoutResult(s -> answers.complete(tenantId, SUBMIT, key, 422, answer));
                yield answer;
            }
            case Unavailable u -> {
                tx.executeWithoutResult(s -> {
                    log.updateState(tenantId, in.paymentId(), SubmissionState.NOT_SENT, null, null);
                    log.append(tenantId, in.paymentId(), in.uetr(), "NOT_SENT", "hub unavailable");
                });
                throw unavailable();
            }
            case TimedOut t -> {
                tx.executeWithoutResult(s -> {
                    log.updateState(tenantId, in.paymentId(), SubmissionState.UNCONFIRMED, null, firstPoll(tenantId));
                    log.append(tenantId, in.paymentId(), in.uetr(), "UNCONFIRMED", "no answer within the ACL timeout");
                });
                throw timeout("The hub did not answer in time. The outcome is not known: query the status, never resubmit.");
            }
        };
    }

    private static String fxQuoteDetail(String code) {
        return switch (code) {
            case "FX_QUOTE_EXPIRED" -> "The FX quote has expired. Ask for a new quote and confirm again.";
            case "FX_QUOTE_MISMATCH" -> "The FX quote was taken for another customer, debit account, amount or service level.";
            case "FX_QUOTE_USED" -> "The FX quote was already used by another order. A quote is single use; ask for a new one.";
            case "FX_QUOTE_REQUIRED" -> "An overseas payment must name the firm FX quote the customer confirmed.";
            case "CORRIDOR_CAP_EXCEEDED" -> "The amount is over the cap of this corridor; it is refused, not split.";
            default -> "The hub does not know this FX quote. Ask for a new quote and confirm again.";
        };
    }

    private boolean insertOrRefuse(String tenantId, PaymentInstruction in, String hash, SubmissionState state, String correlationId) {
        return log.insert(new Submission(tenantId, in.paymentId(), in.endToEndId(), in.uetr(), in.serviceLevel(), in.validUntil(),
                hash, state, null, in.holdReference(), null, correlationId));
    }

    /** The ACL forwards nothing after {@code validUntil} (D-083): refused here, never sent. */
    private SubmitAnswer refuseValidUntil(String tenantId, String key, PaymentInstruction in, String hash, String correlationId,
                                          boolean insert) {
        SubmitAnswer answer = refused(new HubRefusal("VALID_UNTIL_PASSED", "Valid-until passed",
                "The submission's validUntil had passed when the ACL was about to send it, so it was not sent.",
                ReasonCodes.VALID_UNTIL_PASSED, null, null));
        tx.executeWithoutResult(s -> {
            if (insert) {
                insertOrRefuse(tenantId, in, hash, SubmissionState.REFUSED_VALID_UNTIL, correlationId);
            } else {
                log.updateState(tenantId, in.paymentId(), SubmissionState.REFUSED_VALID_UNTIL, null, null);
            }
            log.append(tenantId, in.paymentId(), in.uetr(), "REFUSED", "VALID_UNTIL_PASSED validUntil=" + in.validUntil());
            answers.complete(tenantId, SUBMIT, key, 422, answer);
        });
        return answer;
    }

    /** When an order that has just reached the hub, or may have, is first polled. */
    private Instant firstPoll(String tenantId) {
        return poll.first(backend.capabilities(tenantId).statusPush(), clock.instant());
    }

    /** Capability 6a on the acknowledgement: set only when the submission named a channel hold. */
    private Boolean holdConsumedByHub(String tenantId, String holdReference) {
        return holdReference == null ? null : backend.capabilities(tenantId).consumesHold();
    }

    private SubmitOutcome call(String tenantId, PaymentInstruction in) {
        try {
            return backend.submit(tenantId, in);
        } catch (HubUnavailable e) {
            return new Unavailable();
        } catch (HubTimeout e) {
            return new TimedOut();
        }
    }

    private SubmitAnswer acknowledged(String tenantId, String key, String paymentId, String endToEndId, String uetr,
                                      String holdReference, Acknowledged a) {
        SubmitAnswer answer = new SubmitAnswer(202, new SubmitAck(paymentId, endToEndId, uetr, a.hubReference(), a.ackStatus(),
                a.acknowledgedAt(), holdConsumedByHub(tenantId, holdReference)), null, false);
        tx.executeWithoutResult(s -> {
            log.updateState(tenantId, paymentId, SubmissionState.ACKNOWLEDGED, a.hubReference(), firstPoll(tenantId));
            log.append(tenantId, paymentId, uetr, "ACK", a.ackStatus() + " " + a.hubReference());
            // The acknowledgement is a hub status too: emit it once, like a pushed one (review of #270, S3).
            apply(tenantId, HubMessage.status("ack:" + a.hubReference() + ":" + a.ackStatus(), endToEndId, a.hubReference(),
                    a.ackStatus(), null, null, a.acknowledgedAt()));
        });
        // The acknowledgement is kept first; then the answer to the key. If another request took the key over meanwhile, the
        // known acknowledgement stays and this call answers "in progress".
        tx.executeWithoutResult(s -> answers.complete(tenantId, SUBMIT, key, 202, answer));
        return answer;
    }

    /**
     * A call with a key seen before whose outcome was not stored: ask the hub, never resubmit (D-082, review of #267). The
     * status the query finds goes through the inbox like a pushed one, so it becomes one event (review of #273, S3).
     */
    private SubmitAnswer reconcile(Submission prev, String key) {
        String tenantId = prev.tenantId();
        Optional<HubOrderStatus> found = queryHub(tenantId, prev.endToEndId());
        if (found.isPresent()) {
            HubOrderStatus st = found.get();
            HubMessage learned = HubMessage.status(HubMessage.queriedId(st.hubReference(), st.status(), st.hubSequence()),
                    prev.endToEndId(), st.hubReference(), st.status(), st.isoReasonCode(), st.hubSequence(), st.statusAt());
            if (st.status() == HubStatus.RJCT) {
                String canonical = ReasonCodes.canonical(st.isoReasonCode());
                SubmitAnswer answer = refused(new HubRefusal("HUB_REJECTED", "The hub refused the payment",
                        "The hub refused the payment: " + canonical + ".", canonical, st.isoReasonCode(), st.hubReference()));
                tx.executeWithoutResult(s -> {
                    apply(tenantId, learned);
                    log.updateState(tenantId, prev.paymentId(), SubmissionState.REJECTED, st.hubReference(), null);
                    log.append(tenantId, prev.paymentId(), prev.uetr(), "RECONCILED", st.status() + " " + st.hubReference());
                    answers.complete(tenantId, SUBMIT, key, 422, answer);
                });
                return replayed(answer);
            }
            HubStatus ack = switch (st.status()) {
                case ACTC, ACCP, PDNG -> st.status();
                default -> HubStatus.ACCP; // further than an acknowledgement: the hub has accepted it
            };
            SubmitAnswer answer = new SubmitAnswer(202, new SubmitAck(prev.paymentId(), prev.endToEndId(), prev.uetr(),
                    st.hubReference(), ack, st.statusAt(), holdConsumedByHub(tenantId, prev.holdReference())), null, false);
            tx.executeWithoutResult(s -> {
                apply(tenantId, learned);
                log.updateState(tenantId, prev.paymentId(), SubmissionState.ACKNOWLEDGED, st.hubReference(), firstPoll(tenantId));
                log.append(tenantId, prev.paymentId(), prev.uetr(), "RECONCILED", st.status() + " " + st.hubReference());
                answers.complete(tenantId, SUBMIT, key, 202, answer);
            });
            return replayed(answer);
        }
        if (notFoundIsFinal(prev, clock.instant())) {
            SubmitAnswer answer = refused(new HubRefusal("VALID_UNTIL_PASSED", "Valid-until passed",
                    "The hub never received the payment and refuses it after validUntil.", ReasonCodes.NOT_RECEIVED_BY_HUB, null, null));
            tx.executeWithoutResult(s -> {
                markNotReceived(prev);
                answers.complete(tenantId, SUBMIT, key, 422, answer);
            });
            return replayed(answer);
        }
        throw timeout("The hub does not know the payment yet and the outcome is still not known. It is never resubmitted.");
    }

    /** Final "not received": a terminal state, so the order leaves the poller's queue (review of #273, B1). */
    private void markNotReceived(Submission sub) {
        log.updateState(sub.tenantId(), sub.paymentId(), SubmissionState.NOT_RECEIVED, null, null);
        log.append(sub.tenantId(), sub.paymentId(), sub.uetr(), "NOT_RECEIVED", "not found after validUntil plus the grace");
    }

    private static SubmitAnswer refused(HubRefusal refusal) {
        return new SubmitAnswer(422, null, refusal, false);
    }

    private static SubmitAnswer replayed(SubmitAnswer a) {
        return new SubmitAnswer(a.status(), a.ack(), a.refusal(), true);
    }

    // ---- status ------------------------------------------------------------------------------------------------

    @Override
    public OrderStatus status(String tenantId, String endToEndId) {
        Instant now = clock.instant();
        Optional<Submission> seen = log.findByEndToEndId(tenantId, endToEndId);
        if (seen.isEmpty()) {
            // Nothing was forwarded; only the caller knows its validUntil, so the ACL does not call this final.
            return new OrderStatus(null, endToEndId, null, null, HubStatus.NOT_FOUND, false, false, null, null, null, now, null, null);
        }
        Submission sub = seen.get();
        if (sub.nothingForwarded()) {
            return notFound(sub, notFoundIsFinal(sub, now), now);
        }
        boolean declaredNotReceived = sub.state() == SubmissionState.NOT_RECEIVED;
        Optional<HubOrderStatus> found = queryHub(tenantId, endToEndId);
        if (found.isPresent()) {
            HubOrderStatus st = found.get();
            return new OrderStatus(sub.paymentId(), endToEndId, sub.uetr(), st.hubReference(), st.status(), st.status().isFinal(), true,
                    ReasonCodes.canonical(st.isoReasonCode()), st.isoReasonCode(), sub.validUntil(), st.statusAt(), st.hubSequence(),
                    holdConsumedByHub(tenantId, sub.holdReference()), shown(st.lastTracking()));
        }
        return notFound(sub, declaredNotReceived || notFoundIsFinal(sub, now), now);
    }

    /**
     * D-083 as revised after the review of #267: "not found" is final only after {@code validUntil} plus the clock-skew
     * grace, and only when nothing was forwarded or the backend's hub honours {@code validUntil} (capability 4). Otherwise
     * a submission sent in time can still land at the hub, and the caller sends the order to the four-eyes repair queue.
     */
    private boolean notFoundIsFinal(Submission sub, Instant now) {
        boolean pastGrace = !now.isBefore(sub.validUntil().plus(validUntilGrace));
        return pastGrace && (sub.nothingForwarded() || backend.capabilities(sub.tenantId()).honoursValidUntil());
    }

    private static OrderStatus notFound(Submission sub, boolean isFinal, Instant now) {
        return new OrderStatus(sub.paymentId(), sub.endToEndId(), sub.uetr(), sub.hubReference(), HubStatus.NOT_FOUND, isFinal, true,
                isFinal ? ReasonCodes.NOT_RECEIVED_BY_HUB : null, null, sub.validUntil(), now, null, null);
    }

    private Optional<HubOrderStatus> queryHub(String tenantId, String endToEndId) {
        try {
            return backend.status(tenantId, endToEndId);
        } catch (HubUnavailable e) {
            throw unavailable();
        } catch (HubTimeout e) {
            throw timeout("The hub did not answer the status query in time.");
        }
    }

    // ---- inbound -------------------------------------------------------------------------------------------------

    @Override
    public boolean receive(String tenantId, HubMessage message) {
        return Boolean.TRUE.equals(tx.execute(s -> apply(tenantId, message)));
    }

    /**
     * Inbox, message log and outbox in the caller's transaction. Statuses are relayed as they come, never ranked. The same
     * status learned twice under different message ids (a push and a poll or query of it) becomes one event; a return
     * may repeat.
     */
    private boolean apply(String tenantId, HubMessage m) {
        if (!log.firstSeen(tenantId, m.hubMessageId())) {
            return false;
        }
        Optional<Submission> seen = log.findByEndToEndId(tenantId, m.endToEndId());
        if (seen.isEmpty()) {
            return false; // a status for an order this ACL never submitted; kept in the inbox only
        }
        Submission sub = seen.get();
        boolean repeat = m.status() == sub.lastStatus() && m.status() != HubStatus.RETURNED;
        log.append(tenantId, sub.paymentId(), sub.uetr(), "STATUS", m.status() + " " + m.hubMessageId() + (repeat ? " repeat" : ""));
        if (repeat) {
            return false;
        }
        log.recordLastStatus(tenantId, sub.paymentId(), m.status());
        if (sub.state() == SubmissionState.UNCONFIRMED || sub.state() == SubmissionState.SUBMITTING) {
            log.updateState(tenantId, sub.paymentId(), SubmissionState.ACKNOWLEDGED, m.hubReference(), firstPoll(tenantId));
        }
        Map<String, Object> data = new LinkedHashMap<>();
        data.put("paymentId", sub.paymentId());
        data.put("endToEndId", sub.endToEndId());
        data.put("uetr", sub.uetr());
        putIfSet(data, "hubReference", m.hubReference());
        data.put("hubStatus", m.status().name());
        putIfSet(data, "reasonCode", ReasonCodes.canonical(m.isoReasonCode()));
        putIfSet(data, "isoReasonCode", m.isoReasonCode());
        data.put("hubMessageId", m.hubMessageId());
        putIfSet(data, "hubSequence", m.hubSequence());
        data.put("statusAt", m.statusAt().toString());
        if (m.status() == HubStatus.ACCP || m.status() == HubStatus.PDNG) {
            putIfSet(data, "holdConsumedByHub", holdConsumedByHub(tenantId, sub.holdReference()));
        }
        if (m.returnedAmount() != null) {
            data.put("returnedAmount", Map.of("currency", m.returnedAmount().currency().getCurrencyCode(),
                    "amountMinor", m.returnedAmount().minorUnits()));
            putIfSet(data, "returnReference", m.returnReference());
            putIfSet(data, "recallId", m.recallId());
        }
        events.publish(tenantId, m.status().eventType(), sub.paymentId(), sub.correlationId(), sub.uetr(), data);
        return true;
    }

    @Override
    public boolean receive(String tenantId, CreditAdvice a) {
        return Boolean.TRUE.equals(tx.execute(s -> {
            if (!log.firstSeen(tenantId, a.hubMessageId())) {
                return false;
            }
            Map<String, Object> data = new LinkedHashMap<>();
            data.put("accountId", a.accountId());
            data.put("amount", Map.of("currency", a.amount().currency().getCurrencyCode(), "amountMinor", a.amount().minorUnits()));
            putIfSet(data, "endToEndId", a.endToEndId());
            putIfSet(data, "uetr", a.uetr());
            putIfSet(data, "hubReference", a.hubReference());
            putIfSet(data, "counterpartyNameMasked", a.counterpartyNameMasked());
            putIfSet(data, "serviceLevel", a.serviceLevel());
            data.put("hubMessageId", a.hubMessageId());
            data.put("bookedAt", a.bookedAt().toString());
            // Subject and Kafka key: the account, because a credit advice has no payment (tenantId:accountId).
            events.publish(tenantId, "payment-hub.credit.received.v1", a.accountId(), a.hubMessageId(), a.uetr(), data);
            return true;
        }));
    }

    @Override
    public boolean receive(String tenantId, RecallAnswer a) {
        return Boolean.TRUE.equals(tx.execute(s -> {
            if (!log.firstSeen(tenantId, a.hubMessageId())) {
                return false;
            }
            Optional<Submission> seen = log.findByEndToEndId(tenantId, a.endToEndId());
            if (seen.isEmpty()) {
                return false;
            }
            Submission sub = seen.get();
            log.append(tenantId, sub.paymentId(), sub.uetr(), "RECALL_ANSWER", a.recallId() + " " + (a.accepted() ? "ACCEPTED" : "REJECTED"));
            Map<String, Object> data = new LinkedHashMap<>();
            data.put("paymentId", sub.paymentId());
            data.put("endToEndId", sub.endToEndId());
            data.put("uetr", sub.uetr());
            data.put("recallId", a.recallId());
            data.put("answer", a.accepted() ? "ACCEPTED" : "REJECTED");
            putIfSet(data, "reasonCode", ReasonCodes.canonical(a.isoReasonCode()));
            putIfSet(data, "isoReasonCode", a.isoReasonCode());
            data.put("hubMessageId", a.hubMessageId());
            data.put("answeredAt", a.answeredAt().toString());
            events.publish(tenantId, "payment-hub.recall.answered.v1", sub.paymentId(), sub.correlationId(), sub.uetr(), data);
            return true;
        }));
    }

    /** The tracking step a customer may be told of: a listed step, or the neutral one (D-137). */
    private TrackingStep shown(TrackingStep step) {
        return step == null ? null : trackingVisibility.forCustomer(step);
    }

    @Override
    public boolean receive(String tenantId, TrackingUpdate update) {
        return Boolean.TRUE.equals(tx.execute(s -> {
            if (!log.firstSeen(tenantId, update.hubMessageId())) {
                return false;
            }
            Optional<Submission> seen = log.findByEndToEndId(tenantId, update.endToEndId());
            if (seen.isEmpty()) {
                return false; // a step for an order this ACL never submitted; kept in the inbox only
            }
            Submission sub = seen.get();
            TrackingStep raw = update.step();
            // The raw hub step, whatever it is, stays in the message log for operations and compliance. No event carries it.
            log.append(tenantId, sub.paymentId(), sub.uetr(), "TRACKED", raw.sequence() + " " + raw.step() + " " + update.hubMessageId());
            TrackingStep step = trackingVisibility.forCustomer(raw);
            Map<String, Object> data = new LinkedHashMap<>();
            data.put("paymentId", sub.paymentId());
            data.put("endToEndId", sub.endToEndId());
            data.put("uetr", sub.uetr());
            putIfSet(data, "hubReference", update.hubReference());
            data.put("step", step.step());
            if (step.agentBic() != null || step.agentName() != null) {
                Map<String, Object> agent = new LinkedHashMap<>();
                putIfSet(agent, "bic", step.agentBic());
                putIfSet(agent, "name", step.agentName());
                data.put("agent", agent);
            }
            data.put("sequence", step.sequence());
            data.put("trackedAt", step.trackedAt().toString());
            data.put("hubMessageId", update.hubMessageId());
            events.publish(tenantId, "payment-hub.payment.tracked.v1", sub.paymentId(), sub.correlationId(), sub.uetr(), data);
            return true;
        }));
    }

    @Override
    public FxQuote requestFxQuote(String tenantId, FxQuoteQuery query) {
        FxQuoteOutcome outcome;
        try {
            outcome = backend.requestFxQuote(tenantId, query);
        } catch (HubUnavailable e) {
            throw unavailable();
        } catch (HubTimeout e) {
            throw timeout("The hub did not answer the FX quote request in time.");
        }
        return switch (outcome) {
            case FxQuoted q -> q.quote();
            case FxPairNotSupported p -> throw ProblemException.unprocessable("FX_PAIR_NOT_SUPPORTED", "FX pair not supported",
                    "The hub quotes no rate or fee for this currency pair and service level.");
            case PaymentHubBackend.FxCorridorCapExceeded c -> throw ProblemException.unprocessable("CORRIDOR_CAP_EXCEEDED",
                    "Corridor cap exceeded", "The amount is over the cap of this corridor; it is refused, not split.");
            case FxNotSupported n -> throw ProblemException.unprocessable("CAPABILITY_NOT_SUPPORTED", "Capability not supported",
                    "This hub gives no firm FX quote.");
        };
    }

    private static void putIfSet(Map<String, Object> data, String name, Object value) {
        if (value != null) {
            data.put(name, value);
        }
    }

    /**
     * One round of the poller (capability 1, review of #273 B1). A short transaction claims the due orders fairly across
     * tenants and moves each one's next poll; the hub is called after the commit. An order that learns nothing backs off,
     * so stuck orders never keep newer ones out of a round, and an order of a pushing hub is only rechecked now and then.
     */
    @Override
    public int pollOpenOrders() {
        Instant now = clock.instant();
        List<DueOrder> due = tx.execute(s -> {
            List<DueOrder> claimed = log.claimDue(now, poll.batch());
            for (DueOrder d : claimed) {
                Submission sub = d.submission();
                log.reschedule(sub.tenantId(), sub.paymentId(),
                        poll.next(backend.capabilities(sub.tenantId()).statusPush(), d.attempts(), now));
            }
            return claimed;
        });
        int found = 0;
        for (DueOrder d : due == null ? List.<DueOrder>of() : due) {
            Submission sub = d.submission();
            Optional<HubOrderStatus> st;
            try {
                st = backend.status(sub.tenantId(), sub.endToEndId());
            } catch (HubUnavailable | HubTimeout e) {
                continue; // next round
            }
            if (st.isPresent()) {
                HubOrderStatus s = st.get();
                if (s.status() != sub.lastStatus() && receive(sub.tenantId(), HubMessage.status(
                        HubMessage.polledId(s.hubReference(), s.status(), s.hubSequence()), sub.endToEndId(), s.hubReference(),
                        s.status(), s.isoReasonCode(), s.hubSequence(), s.statusAt()))) {
                    found++;
                }
            } else if (sub.state() == SubmissionState.UNCONFIRMED && notFoundIsFinal(sub, clock.instant())) {
                tx.executeWithoutResult(s -> log.findByPaymentId(sub.tenantId(), sub.paymentId())
                        .filter(current -> current.state() == SubmissionState.UNCONFIRMED)
                        .ifPresent(this::markNotReceived));
            }
        }
        return found;
    }

    // ---- recalls, proxies, availability ----------------------------------------------------------------------------

    @Override
    public RecallAnswerView requestRecall(String tenantId, String key, String endToEndId, RecallRequest request) {
        Submission sub = log.findByEndToEndId(tenantId, endToEndId)
                .orElseThrow(() -> ProblemException.notFound("PAYMENT_ORDER_NOT_FOUND", "No payment order " + endToEndId + "."));
        String hash = Idempotency.hash(endToEndId + "|" + request);
        Optional<AnswerStore.Stored<RecallAnswerView>> stored = answers.claim(tenantId, RECALL, key, hash, RecallAnswerView.class);
        if (stored.isPresent()) {
            RecallAnswerView first = stored.get().answer();
            return new RecallAnswerView(first.status(), first.recall(), first.refusal(), true);
        }
        try {
            String recallId = recallIds.get();
            tx.executeWithoutResult(s -> log.append(tenantId, sub.paymentId(), sub.uetr(), "RECALL_REQUEST",
                    recallId + " " + request.reason() + " " + request.caseReference()));
            RecallOutcome outcome;
            try {
                outcome = backend.requestRecall(tenantId, endToEndId, recallId, request);
            } catch (HubUnavailable e) {
                throw unavailable();
            } catch (HubTimeout e) {
                throw timeout("The hub did not answer the recall request in time; read the recall before asking again.");
            }
            return switch (outcome) {
                case RecallRequested r -> {
                    RecallAnswerView answer = new RecallAnswerView(202, r.recall(), null, false);
                    tx.executeWithoutResult(s -> answers.complete(tenantId, RECALL, key, 202, answer));
                    yield answer;
                }
                case RecallNotAllowed n -> {
                    RecallAnswerView answer = new RecallAnswerView(422, null, new HubRefusal("RECALL_NOT_ALLOWED", "Recall not allowed",
                            "Only a settled payment can be recalled.", null, null, sub.hubReference()), false);
                    tx.executeWithoutResult(s -> answers.complete(tenantId, RECALL, key, 422, answer));
                    yield answer;
                }
                case RecallAlreadyOpen o -> throw ProblemException.conflict("RECALL_ALREADY_OPEN", "A recall is already open for this payment.");
                case OrderUnknown u -> throw ProblemException.notFound("PAYMENT_ORDER_NOT_FOUND", "The hub does not know " + endToEndId + ".");
            };
        } catch (RuntimeException e) {
            answers.abandon(tenantId, RECALL, key);
            throw e;
        }
    }

    @Override
    public RecallView recall(String tenantId, String endToEndId, String recallId) {
        if (log.findByEndToEndId(tenantId, endToEndId).isEmpty()) {
            throw ProblemException.notFound("RECALL_NOT_FOUND", "No recall " + recallId + ".");
        }
        try {
            return backend.recall(tenantId, endToEndId, recallId)
                    .orElseThrow(() -> ProblemException.notFound("RECALL_NOT_FOUND", "No recall " + recallId + "."));
        } catch (HubUnavailable | HubTimeout e) {
            throw unavailable();
        }
    }

    @Override
    public ProxyResolved lookupProxy(String tenantId, ProxyQuery query) {
        PaymentHubBackend.ProxyOutcome outcome;
        try {
            outcome = backend.lookupProxy(tenantId, query);
        } catch (HubUnavailable e) {
            throw unavailable();
        } catch (HubTimeout e) {
            throw timeout("The hub did not answer the proxy lookup in time.");
        }
        return switch (outcome) {
            case ProxyResolved r -> r;
            case ProxyNotFound n -> throw ProblemException.notFound("PROXY_NOT_FOUND", "The proxy is not registered.");
            case ProxyRateLimited l -> throw new ProblemException(429, "PROXY_LOOKUP_RATE_LIMITED", "Too many lookups",
                    "The hub's lookup limit was reached. Retry later.");
        };
    }

    @Override
    public RegistrationAnswer registerProxy(String tenantId, String key, ProxyRegistrationRequest request) {
        String hash = Idempotency.hash(request.toString());
        Optional<AnswerStore.Stored<RegistrationAnswer>> stored = answers.claim(tenantId, REGISTER_PROXY, key, hash, RegistrationAnswer.class);
        if (stored.isPresent()) {
            RegistrationAnswer first = stored.get().answer();
            return new RegistrationAnswer(first.status(), first.registration(), first.refusal(), true);
        }
        try {
            RegistrationOutcome outcome;
            try {
                outcome = backend.registerProxy(tenantId, request);
            } catch (HubUnavailable e) {
                throw unavailable();
            } catch (HubTimeout e) {
                throw timeout("The hub did not answer the registration in time; list the customer's proxies before asking again.");
            }
            RegistrationAnswer answer = switch (outcome) {
                case Registered r -> new RegistrationAnswer(201, r.registration(), null, false);
                case AlreadyRegistered a -> new RegistrationAnswer(422, null, new HubRefusal("PROXY_ALREADY_REGISTERED",
                        "Proxy already registered", "This proxy is already linked at this bank.", null, null, null), false);
                case RegisteredAtOtherBank o -> new RegistrationAnswer(422, null, new HubRefusal("PROXY_REGISTERED_AT_OTHER_BANK",
                        "Proxy linked at another bank", "This proxy is linked at another bank. Remove it there first.",
                        null, null, null), false);
            };
            tx.executeWithoutResult(s -> answers.complete(tenantId, REGISTER_PROXY, key, answer.status(), answer));
            return answer;
        } catch (RuntimeException e) {
            answers.abandon(tenantId, REGISTER_PROXY, key);
            throw e;
        }
    }

    @Override
    public List<ProxyRegistration> proxyRegistrations(String tenantId, String customerId) {
        try {
            return backend.proxyRegistrations(tenantId, customerId);
        } catch (HubUnavailable e) {
            throw unavailable();
        } catch (HubTimeout e) {
            throw timeout("The hub did not answer in time.");
        }
    }

    @Override
    public RemovalAnswer removeProxy(String tenantId, String key, String registrationId, String customerId) {
        String hash = Idempotency.hash(registrationId + "|" + customerId);
        Optional<AnswerStore.Stored<RemovalAnswer>> stored = answers.claim(tenantId, REMOVE_PROXY, key, hash, RemovalAnswer.class);
        if (stored.isPresent()) {
            RemovalAnswer first = stored.get().answer();
            return new RemovalAnswer(first.status(), first.refusal(), true);
        }
        try {
            RemovalOutcome outcome;
            try {
                outcome = backend.removeProxy(tenantId, registrationId, customerId);
            } catch (HubUnavailable e) {
                throw unavailable();
            } catch (HubTimeout e) {
                throw timeout("The hub did not answer the removal in time; list the customer's proxies before asking again.");
            }
            RemovalAnswer answer = switch (outcome) {
                case Removed r -> new RemovalAnswer(204, null, false);
                case NotOwned n -> new RemovalAnswer(422, new HubRefusal("PROXY_NOT_OWNED", "Proxy not owned",
                        "This registration belongs to another customer.", null, null, null), false);
                case RegistrationNotFound n -> throw ProblemException.notFound("PROXY_REGISTRATION_NOT_FOUND",
                        "No proxy registration " + registrationId + ".");
            };
            tx.executeWithoutResult(s -> answers.complete(tenantId, REMOVE_PROXY, key, answer.status(), answer));
            return answer;
        } catch (RuntimeException e) {
            answers.abandon(tenantId, REMOVE_PROXY, key);
            throw e;
        }
    }

    // ---- GIRO mandates (#313, #314) ----------------------------------------------------------------------------------

    @Override
    public List<Mandate> mandates(String tenantId, String customerId, Mandate.Status status) {
        try {
            return backend.mandates(tenantId, customerId, status);
        } catch (HubUnavailable e) {
            throw unavailable();
        } catch (HubTimeout e) {
            throw timeout("The hub did not answer in time.");
        }
    }

    @Override
    public Mandate mandate(String tenantId, String customerId, String mandateId) {
        try {
            return backend.mandate(tenantId, customerId, mandateId).orElseThrow(() -> mandateNotFound(mandateId));
        } catch (HubUnavailable e) {
            throw unavailable();
        } catch (HubTimeout e) {
            throw timeout("The hub did not answer in time; read the mandate again before asking.");
        }
    }

    @Override
    public MandateAnswer approveMandate(String tenantId, String key, String mandateId, String customerId, Money limit) {
        return mandateWrite(tenantId, key, APPROVE_MANDATE, mandateId + "|" + customerId + "|" + limit,
                () -> backend.approveMandate(tenantId, customerId, mandateId, limit), mandateId);
    }

    @Override
    public MandateAnswer setMandateLimit(String tenantId, String key, String mandateId, String customerId, Money limit,
                                         boolean stepUpProved) {
        return mandateWrite(tenantId, key, SET_MANDATE_LIMIT, mandateId + "|" + customerId + "|" + limit + "|" + stepUpProved,
                () -> backend.setMandateLimit(tenantId, customerId, mandateId, limit, stepUpProved), mandateId);
    }

    @Override
    public AccountStateAnswer applyAccountState(String tenantId, String key, String accountId, String accountState, Long stateVersion) {
        Optional<AnswerStore.Stored<AccountStateAnswer>> stored = answers.claim(tenantId, APPLY_ACCOUNT_STATE, key,
                Idempotency.hash(accountId + "|" + accountState + "|" + stateVersion), AccountStateAnswer.class);
        if (stored.isPresent()) {
            return new AccountStateAnswer(stored.get().answer().mandateIds(), true);
        }
        try {
            PaymentHubBackend.AccountStateOutcome outcome;
            try {
                outcome = backend.applyAccountState(tenantId, accountId, accountState, stateVersion);
            } catch (HubUnavailable e) {
                throw unavailable();
            } catch (HubTimeout e) {
                throw timeout("The hub did not answer in time; repeat the call with the same key.");
            }
            AccountStateAnswer answer = switch (outcome) {
                case PaymentHubBackend.AccountStateApplied a -> new AccountStateAnswer(a.mandateIds(), false);
                case PaymentHubBackend.AccountStateStale s -> throw ProblemException.conflict("ACCOUNT_STATE_STALE",
                        "A later state of this account was already applied, so this older one is ignored.");
                case PaymentHubBackend.AccountStateTooMany t -> throw new ProblemException(400, "VALIDATION_FAILED", "Validation failed",
                        "More than " + PaymentHubBackend.MAX_ACCOUNT_STATE_MANDATES + " mandates would change; nothing was changed.");
            };
            tx.executeWithoutResult(s -> answers.complete(tenantId, APPLY_ACCOUNT_STATE, key, 200, answer));
            return answer;
        } catch (RuntimeException e) {
            answers.abandon(tenantId, APPLY_ACCOUNT_STATE, key);
            throw e;
        }
    }

    @Override
    public MandateAnswer rejectMandate(String tenantId, String key, String mandateId, String customerId) {
        return mandateWrite(tenantId, key, REJECT_MANDATE, mandateId + "|" + customerId,
                () -> backend.rejectMandate(tenantId, customerId, mandateId), mandateId);
    }

    @Override
    public MandateAnswer cancelMandate(String tenantId, String key, String mandateId, String customerId) {
        return mandateWrite(tenantId, key, CANCEL_MANDATE, mandateId + "|" + customerId,
                () -> backend.cancelMandate(tenantId, customerId, mandateId), mandateId);
    }

    /**
     * Claim the key, ask the hub outside any transaction (T-07), store the answer. Only a {@code 200} is stored; a refusal is a
     * Problem and the key is released, so the same request is decided again on the state the hub then has. A {@code 504} leaves
     * the outcome unknown: the caller reads the mandate before it repeats the call with the same key.
     */
    private MandateAnswer mandateWrite(String tenantId, String key, String operation, String requestText, Supplier<MandateOutcome> call,
                                       String mandateId) {
        Optional<AnswerStore.Stored<MandateAnswer>> stored = answers.claim(tenantId, operation, key, Idempotency.hash(requestText),
                MandateAnswer.class);
        if (stored.isPresent()) {
            MandateAnswer first = stored.get().answer();
            return new MandateAnswer(first.status(), first.mandate(), true);
        }
        try {
            MandateOutcome outcome;
            try {
                outcome = call.get();
            } catch (HubUnavailable e) {
                throw unavailable();
            } catch (HubTimeout e) {
                throw timeout("The hub did not answer in time, so the outcome is not known; read the mandate, then repeat the call with the same key.");
            }
            MandateAnswer answer = switch (outcome) {
                case MandateDone d -> new MandateAnswer(200, d.mandate(), false);
                case MandateUnknown u -> throw mandateNotFound(mandateId);
                case MandateStepUpRequired r -> throw new ProblemException(400, "VALIDATION_FAILED", "Validation failed",
                        "stepUpReference is required when the limit is higher than the one in force.");
                case MandateStateConflict c -> throw ProblemException.conflict("MANDATE_STATE_CONFLICT",
                        "The mandate is " + c.status() + ", so this change does not apply.");
                case MandateRequestLapsed l -> throw ProblemException.unprocessable("MANDATE_REQUEST_EXPIRED", "Request expired",
                        "The organisation's request lapsed before it was answered.");
                case MandateLimitInvalid i -> throw ProblemException.unprocessable("MANDATE_LIMIT_EXCEEDS_REQUEST", "Limit too high",
                        "The limit is not above zero, is above what the organisation asked, or is in another currency.");
            };
            tx.executeWithoutResult(s -> answers.complete(tenantId, operation, key, answer.status(), answer));
            return answer;
        } catch (RuntimeException e) {
            answers.abandon(tenantId, operation, key);
            throw e;
        }
    }

    private static ProblemException mandateNotFound(String mandateId) {
        return ProblemException.notFound("MANDATE_NOT_FOUND", "No mandate " + mandateId + " for this customer.");
    }

    @Override
    public boolean receive(String tenantId, MandateNotice notice) {
        return Boolean.TRUE.equals(tx.execute(s -> {
            if (!log.firstSeen(tenantId, notice.hubMessageId())) {
                return false;
            }
            Map<String, Object> data = new LinkedHashMap<>();
            String type;
            Mandate m;
            switch (notice) {
                case MandateNotice.Requested r -> {
                    type = "payment-hub.mandate.requested.v1";
                    m = r.mandate();
                    mandateFacts(data, m);
                    putIfSet(data, "billerReference", m.billerReference());
                    data.put("requestedLimit", money(m.requestedLimit()));
                    data.put("hubMessageId", r.hubMessageId());
                    data.put("requestedAt", m.requestedAt().toString());
                    data.put("requestExpiresAt", m.requestExpiresAt().toString());
                }
                case MandateNotice.Changed c -> {
                    type = "payment-hub.mandate.changed.v1";
                    m = c.mandate();
                    data.put("mandateId", m.mandateId());
                    data.put("version", m.version());
                    data.put("customerId", m.customerId());
                    data.put("accountId", m.accountId());
                    data.put("status", m.status().name());
                    if (m.suspended()) {
                        data.put("suspended", true);
                    }
                    if (m.perDebitLimit() != null) {
                        data.put("perDebitLimit", money(m.perDebitLimit()));
                    }
                    data.put("change", c.change());
                    data.put("changedBy", c.changedBy());
                    data.put("hubMessageId", c.hubMessageId());
                    data.put("changedAt", c.changedAt().toString());
                }
                case MandateNotice.DebitAdvised d -> {
                    type = "payment-hub.debit.advised.v1";
                    m = d.mandate();
                    data.put("debitId", d.debitId());
                    data.put("mandateId", m.mandateId());
                    data.put("customerId", m.customerId());
                    data.put("accountId", m.accountId());
                    data.put("billerId", m.billerId());
                    data.put("billerName", m.billerName());
                    data.put("amount", money(d.amount()));
                    data.put("outcome", d.outcome());
                    putIfSet(data, "reasonCode", d.reasonCode());
                    putIfSet(data, "isoReasonCode", d.isoReasonCode());
                    putIfSet(data, "valueDate", d.valueDate() == null ? null : d.valueDate().toString());
                    data.put("hubMessageId", d.hubMessageId());
                    data.put("advisedAt", d.advisedAt().toString());
                }
            }
            // Subject and Kafka key: the mandate, so its changes and its debit advices stay in order (tenantId:mandateId).
            events.publish(tenantId, type, m.mandateId(), notice.hubMessageId(), null, data);
            return true;
        }));
    }

    private static void mandateFacts(Map<String, Object> data, Mandate m) {
        data.put("mandateId", m.mandateId());
        data.put("version", m.version());
        data.put("customerId", m.customerId());
        data.put("accountId", m.accountId());
        data.put("billerId", m.billerId());
        data.put("billerName", m.billerName());
    }

    private static Map<String, Object> money(Money m) {
        return Map.of("currency", m.currency().getCurrencyCode(), "amountMinor", m.minorUnits());
    }

    @Override
    public List<Availability> availability(String tenantId) {
        try {
            return backend.availability(tenantId);
        } catch (HubUnavailable | HubTimeout e) {
            throw unavailable();
        }
    }

    private static ProblemException unavailable() {
        return ProblemException.unavailable("HUB_UNAVAILABLE", "The hub is not reachable; nothing was sent.");
    }

    private static ProblemException timeout(String detail) {
        return new ProblemException(504, "HUB_TIMEOUT", "Hub timeout", detail);
    }
}
