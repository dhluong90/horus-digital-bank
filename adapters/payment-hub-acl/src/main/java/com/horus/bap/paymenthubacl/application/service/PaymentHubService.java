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
import com.horus.bap.paymenthubacl.application.port.out.PaymentHubBackend.HubOrderStatus;
import com.horus.bap.paymenthubacl.application.port.out.PaymentHubBackend.HubTimeout;
import com.horus.bap.paymenthubacl.application.port.out.PaymentHubBackend.HubUnavailable;
import com.horus.bap.paymenthubacl.application.port.out.PaymentHubBackend.OrderUnknown;
import com.horus.bap.paymenthubacl.application.port.out.PaymentHubBackend.ProxyNotFound;
import com.horus.bap.paymenthubacl.application.port.out.PaymentHubBackend.ProxyQuery;
import com.horus.bap.paymenthubacl.application.port.out.PaymentHubBackend.ProxyRateLimited;
import com.horus.bap.paymenthubacl.application.port.out.PaymentHubBackend.ProxyResolved;
import com.horus.bap.paymenthubacl.application.port.out.PaymentHubBackend.RecallAlreadyOpen;
import com.horus.bap.paymenthubacl.application.port.out.PaymentHubBackend.RecallNotAllowed;
import com.horus.bap.paymenthubacl.application.port.out.PaymentHubBackend.RecallOutcome;
import com.horus.bap.paymenthubacl.application.port.out.PaymentHubBackend.RecallRequest;
import com.horus.bap.paymenthubacl.application.port.out.PaymentHubBackend.RecallRequested;
import com.horus.bap.paymenthubacl.application.port.out.PaymentHubBackend.Rejected;
import com.horus.bap.paymenthubacl.application.port.out.PaymentHubBackend.SubmitOutcome;
import com.horus.bap.paymenthubacl.application.port.out.PaymentHubBackend.TimedOut;
import com.horus.bap.paymenthubacl.application.port.out.PaymentHubBackend.Unavailable;
import com.horus.bap.paymenthubacl.domain.model.HubMessage;
import com.horus.bap.paymenthubacl.domain.model.HubStatus;
import com.horus.bap.paymenthubacl.domain.model.PaymentInstruction;
import com.horus.bap.paymenthubacl.domain.model.ReasonCodes;
import com.horus.bap.paymenthubacl.domain.model.RecallAnswer;
import com.horus.bap.paymenthubacl.domain.model.RecallView;
import com.horus.bap.paymenthubacl.domain.model.Submission;
import com.horus.bap.paymenthubacl.domain.model.SubmissionState;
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
 * acknowledgement, a push or a poll, goes through the inbox once and becomes one event.
 */
public final class PaymentHubService implements PaymentHubUseCase, HubInbound {

    static final String SUBMIT = "submitPaymentOrder";
    static final String RECALL = "requestPaymentRecall";

    private final PaymentHubBackend backend;
    private final MessageLog log;
    private final HubEvents events;
    private final AnswerStore answers;
    private final TransactionTemplate tx;
    private final Clock clock;
    private final Supplier<String> recallIds;
    private final int pollBatch;
    private final Duration validUntilGrace;

    public PaymentHubService(PaymentHubBackend backend, MessageLog log, HubEvents events, AnswerStore answers,
                             TransactionTemplate tx, Clock clock, Supplier<String> recallIds, int pollBatch,
                             Duration validUntilGrace) {
        this.backend = backend;
        this.log = log;
        this.events = events;
        this.answers = answers;
        this.tx = tx;
        this.clock = clock;
        this.recallIds = recallIds;
        this.pollBatch = pollBatch;
        this.validUntilGrace = validUntilGrace;
    }

    // ---- submit -------------------------------------------------------------------------------------------------

    @Override
    public SubmitAnswer submit(String tenantId, String key, PaymentInstruction instruction, String correlationId) {
        if (!key.equals(instruction.paymentId())) {
            throw new ProblemException(400, "VALIDATION_FAILED", "Validation failed", "Idempotency-Key must equal paymentId.",
                    List.of(new ProblemBody.Violation("Idempotency-Key", "MISMATCH", "must equal paymentId")));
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
            SubmitAnswer answer = refused(new HubRefusal("VALID_UNTIL_PASSED", "Valid-until passed",
                    "The submission reached the ACL after its validUntil and was not sent.", ReasonCodes.VALID_UNTIL_PASSED, null, null));
            tx.executeWithoutResult(s -> {
                if (earlier.isEmpty()) {
                    insertOrRefuse(tenantId, in, hash, SubmissionState.REFUSED_VALID_UNTIL, correlationId);
                } else {
                    log.updateState(tenantId, in.paymentId(), SubmissionState.REFUSED_VALID_UNTIL, null);
                }
                log.append(tenantId, in.paymentId(), in.uetr(), "REFUSED", "VALID_UNTIL_PASSED validUntil=" + in.validUntil());
                answers.complete(tenantId, SUBMIT, key, 422, answer);
            });
            return answer;
        }
        Boolean fresh = tx.execute(s -> {
            if (earlier.isEmpty()) {
                if (!insertOrRefuse(tenantId, in, hash, SubmissionState.SUBMITTING, correlationId)) {
                    return false;
                }
            } else {
                log.updateState(tenantId, in.paymentId(), SubmissionState.SUBMITTING, null);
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
        SubmitOutcome outcome = call(tenantId, in);
        return switch (outcome) {
            case Acknowledged a -> acknowledged(tenantId, key, in.paymentId(), in.endToEndId(), in.uetr(), a);
            case Rejected r -> {
                String canonical = ReasonCodes.canonical(r.isoReasonCode());
                SubmitAnswer answer = refused(new HubRefusal("HUB_REJECTED", "The hub refused the payment",
                        "The hub refused the payment: " + canonical + ".", canonical, r.isoReasonCode(), r.hubReference()));
                tx.executeWithoutResult(s -> {
                    log.updateState(tenantId, in.paymentId(), SubmissionState.REJECTED, r.hubReference());
                    log.append(tenantId, in.paymentId(), in.uetr(), "REJECTED", r.isoReasonCode());
                    answers.complete(tenantId, SUBMIT, key, 422, answer);
                });
                yield answer;
            }
            case Unavailable u -> {
                tx.executeWithoutResult(s -> {
                    log.updateState(tenantId, in.paymentId(), SubmissionState.NOT_SENT, null);
                    log.append(tenantId, in.paymentId(), in.uetr(), "NOT_SENT", "hub unavailable");
                });
                throw unavailable();
            }
            case TimedOut t -> {
                tx.executeWithoutResult(s -> {
                    log.updateState(tenantId, in.paymentId(), SubmissionState.UNCONFIRMED, null);
                    log.append(tenantId, in.paymentId(), in.uetr(), "UNCONFIRMED", "no answer within the ACL timeout");
                });
                throw timeout("The hub did not answer in time. The outcome is not known: query the status, never resubmit.");
            }
        };
    }

    private boolean insertOrRefuse(String tenantId, PaymentInstruction in, String hash, SubmissionState state, String correlationId) {
        return log.insert(new Submission(tenantId, in.paymentId(), in.endToEndId(), in.uetr(), in.serviceLevel(), in.validUntil(),
                hash, state, null, null, correlationId));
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

    private SubmitAnswer acknowledged(String tenantId, String key, String paymentId, String endToEndId, String uetr, Acknowledged a) {
        SubmitAnswer answer = new SubmitAnswer(202,
                new SubmitAck(paymentId, endToEndId, uetr, a.hubReference(), a.ackStatus(), a.acknowledgedAt()), null, false);
        tx.executeWithoutResult(s -> {
            log.updateState(tenantId, paymentId, SubmissionState.ACKNOWLEDGED, a.hubReference());
            log.append(tenantId, paymentId, uetr, "ACK", a.ackStatus() + " " + a.hubReference());
            // The acknowledgement is a hub status too: emit it once, like a pushed one (review of #270, S3).
            apply(tenantId, HubMessage.status("ack:" + a.hubReference() + ":" + a.ackStatus(), endToEndId, a.hubReference(),
                    a.ackStatus(), null, null, a.acknowledgedAt()));
            answers.complete(tenantId, SUBMIT, key, 202, answer);
        });
        return answer;
    }

    /** A call with a key seen before whose outcome was not stored: ask the hub, never resubmit (D-082, review of #267). */
    private SubmitAnswer reconcile(Submission prev, String key) {
        String tenantId = prev.tenantId();
        Optional<HubOrderStatus> found = queryHub(tenantId, prev.endToEndId());
        if (found.isPresent()) {
            HubOrderStatus st = found.get();
            if (st.status() == HubStatus.RJCT) {
                String canonical = ReasonCodes.canonical(st.isoReasonCode());
                SubmitAnswer answer = refused(new HubRefusal("HUB_REJECTED", "The hub refused the payment",
                        "The hub refused the payment: " + canonical + ".", canonical, st.isoReasonCode(), st.hubReference()));
                tx.executeWithoutResult(s -> {
                    log.updateState(tenantId, prev.paymentId(), SubmissionState.REJECTED, st.hubReference());
                    answers.complete(tenantId, SUBMIT, key, 422, answer);
                });
                return replayed(answer);
            }
            HubStatus ack = switch (st.status()) {
                case ACTC, ACCP, PDNG -> st.status();
                default -> HubStatus.ACCP; // further than an acknowledgement: the hub has accepted it
            };
            SubmitAnswer answer = new SubmitAnswer(202, new SubmitAck(prev.paymentId(), prev.endToEndId(), prev.uetr(),
                    st.hubReference(), ack, st.statusAt()), null, false);
            tx.executeWithoutResult(s -> {
                log.updateState(tenantId, prev.paymentId(), SubmissionState.ACKNOWLEDGED, st.hubReference());
                log.append(tenantId, prev.paymentId(), prev.uetr(), "RECONCILED", st.status() + " " + st.hubReference());
                answers.complete(tenantId, SUBMIT, key, 202, answer);
            });
            return replayed(answer);
        }
        if (notFoundIsFinal(prev, clock.instant())) {
            SubmitAnswer answer = refused(new HubRefusal("VALID_UNTIL_PASSED", "Valid-until passed",
                    "The hub never received the payment and refuses it after validUntil.", ReasonCodes.NOT_RECEIVED_BY_HUB, null, null));
            tx.executeWithoutResult(s -> {
                log.append(tenantId, prev.paymentId(), prev.uetr(), "NOT_RECEIVED", "not found after validUntil");
                answers.complete(tenantId, SUBMIT, key, 422, answer);
            });
            return replayed(answer);
        }
        throw timeout("The hub does not know the payment yet and the outcome is still not known. It is never resubmitted.");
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
            return new OrderStatus(null, endToEndId, null, null, HubStatus.NOT_FOUND, false, false, null, null, null, now, null);
        }
        Submission sub = seen.get();
        if (sub.nothingForwarded()) {
            return notFound(sub, notFoundIsFinal(sub, now), now);
        }
        Optional<HubOrderStatus> found = queryHub(tenantId, endToEndId);
        if (found.isPresent()) {
            HubOrderStatus st = found.get();
            return new OrderStatus(sub.paymentId(), endToEndId, sub.uetr(), st.hubReference(), st.status(), st.status().isFinal(), true,
                    ReasonCodes.canonical(st.isoReasonCode()), st.isoReasonCode(), sub.validUntil(), st.statusAt(), st.hubSequence());
        }
        return notFound(sub, notFoundIsFinal(sub, now), now);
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
                isFinal ? ReasonCodes.NOT_RECEIVED_BY_HUB : null, null, sub.validUntil(), now, null);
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

    /** Inbox, message log and outbox in the caller's transaction. Statuses are relayed as they come, never ranked. */
    private boolean apply(String tenantId, HubMessage m) {
        if (!log.firstSeen(tenantId, m.hubMessageId())) {
            return false;
        }
        Optional<Submission> seen = log.findByEndToEndId(tenantId, m.endToEndId());
        if (seen.isEmpty()) {
            return false; // a status for an order this ACL never submitted; kept in the inbox only
        }
        Submission sub = seen.get();
        log.append(tenantId, sub.paymentId(), sub.uetr(), "STATUS", m.status() + " " + m.hubMessageId());
        log.recordLastStatus(tenantId, sub.paymentId(), m.status());
        if (sub.state() == SubmissionState.UNCONFIRMED || sub.state() == SubmissionState.SUBMITTING) {
            log.updateState(tenantId, sub.paymentId(), SubmissionState.ACKNOWLEDGED, m.hubReference());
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

    private static void putIfSet(Map<String, Object> data, String name, Object value) {
        if (value != null) {
            data.put(name, value);
        }
    }

    @Override
    public int pollOpenOrders() {
        int found = 0;
        for (Submission sub : log.open(pollBatch)) {
            if (backend.capabilities(sub.tenantId()).statusPush()) {
                continue;
            }
            Optional<HubOrderStatus> st;
            try {
                st = backend.status(sub.tenantId(), sub.endToEndId());
            } catch (HubUnavailable | HubTimeout e) {
                continue; // next round
            }
            if (st.isPresent() && st.get().status() != sub.lastStatus()) {
                HubOrderStatus s = st.get();
                if (receive(sub.tenantId(), HubMessage.status(HubMessage.polledId(s.hubReference(), s.status(), s.hubSequence()),
                        sub.endToEndId(), s.hubReference(), s.status(), s.isoReasonCode(), s.hubSequence(), s.statusAt()))) {
                    found++;
                }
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
