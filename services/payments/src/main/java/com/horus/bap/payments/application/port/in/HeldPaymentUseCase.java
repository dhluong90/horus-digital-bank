package com.horus.bap.payments.application.port.in;

import com.horus.bap.payments.domain.model.HeldPaymentDecision;
import com.horus.bap.payments.domain.model.HeldPaymentDecision.Outcome;
import com.horus.bap.payments.domain.model.HeldPaymentDecision.Status;
import com.horus.bap.payments.domain.model.ops.OpsActor;
import java.util.Set;
import java.util.function.Supplier;

/** A two-person decision on a payment held for a check (D-148, D-149). Every command runs in the caller's transaction. */
public interface HeldPaymentUseCase {

    /**
     * The signed-in person and the customer ids the same person holds. {@code linkedCustomerIds} is null when the token does not say; the
     * command is then refused, because nobody can tell whether the operator is the paying customer.
     */
    record Operator(OpsActor person, Set<String> linkedCustomerIds) {
    }

    record Propose(String tenantId, String paymentId, Outcome outcome, String reason, Operator maker, String correlationId) {
    }

    /** {@code reason} is null on an approval. */
    record Decide(String tenantId, String decisionId, long expectedVersion, String reason, Operator checker, String correlationId) {
    }

    /** The three commands, named as in the audit row of a refused attempt. */
    enum Step { PROPOSE, APPROVE, REJECT }

    /**
     * Both extras are null once the proposal no longer waits. {@code nameCheckEnded} says whether the payment's name check has ended, so that
     * letting the payment go would only get it refused; it is also null for a payment that is not paid by a name check.
     */
    record View(HeldPaymentDecision decision, Long secondsLeft, Boolean nameCheckEnded) {
    }

    /**
     * Runs a command, transaction included, and records a refused attempt after that transaction has ended, so the record needs no second
     * database connection while the first holds the order. {@link #requireRole} and the three commands must run inside it: a refusal that
     * is not recorded here reaches the caller as an error, never as a success.
     */
    <T> T recordingRefusals(Supplier<T> command);

    /**
     * Refuses with 403 a person without the role of the step, and records the attempt when the payment or decision exists. The commands
     * check it themselves too; a caller runs it first, so that a request is not examined and a stored answer not replayed without the role.
     *
     * @param id the payment for PROPOSE, the decision for the other two; may be null or unknown
     */
    void requireRole(String tenantId, Step step, String id, Operator operator);

    View propose(Propose command);

    View approve(Decide command);

    View reject(Decide command);

    View get(String tenantId, String decisionId);

    Paged<View> list(String tenantId, Status status, String paymentId, String cursor, int limit);

    /**
     * The old service route that released a held payment ({@code :clear-review}). It changes nothing: it records the call and the caller,
     * logs a warning and always fails with 409 PAYMENT_STATE_CONFLICT (404 for an unknown payment). Runs outside any transaction.
     */
    void refuseOldRelease(String tenantId, String paymentId, String subject);
}
