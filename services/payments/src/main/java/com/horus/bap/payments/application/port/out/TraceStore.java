package com.horus.bap.payments.application.port.out;

import com.horus.bap.payments.application.port.in.TraceUseCase;
import java.time.Instant;
import java.util.List;
import java.util.Optional;

/** The read side of search and trace, and the rule decisions and operator audit it keeps. Every query carries the tenant. */
public interface TraceStore {

    /** What the search and the trace read of an order. Names are raw here: the service masks the payer, and takes the payee it shows from {@code MaskedPayees}. */
    record OrderRow(String paymentId, String paymentType, String partyId, String status, String currency, long amountMinor,
                    String endToEndId, String uetr, String hubReference, String hubStatus, String debtorName, String creditorName,
                    Instant createdAt, Instant submittedAt, Instant statusAt, String reasonCode, String submissionState,
                    String repairCaseId) {
    }

    /** An order event of the outbox: a step the process or the hub moved the order through. */
    record OrderEvent(String type, Instant at, String status, String previousStatus, String reasonCode, String hubStatus,
                      String hubReference) {
    }

    record HubInboxRow(String eventType, Instant receivedAt) {
    }

    /** An audit row from any of the payment's trails. */
    record AuditRow(String source, String action, String actor, String role, String detail, Instant at) {
    }

    /** Newest first; after the cursor (createdAt, paymentId); at most {@code limit} rows. */
    List<OrderRow> search(String tenantId, TraceUseCase.SearchQuery q, Instant afterAt, String afterId, int limit);

    Optional<OrderRow> order(String tenantId, String paymentId);

    List<OrderEvent> orderEvents(String tenantId, String paymentId);

    List<HubInboxRow> hubInbox(String tenantId, String paymentId);

    List<TraceUseCase.RuleDecision> decisions(String tenantId, String paymentId);

    List<AuditRow> audit(String tenantId, String paymentId);

    /** False when the decision key was recorded already. */
    boolean insertDecision(TraceUseCase.RuleDecision d, String decisionId);

    boolean orderExists(String tenantId, String paymentId);

    void opsAudit(String tenantId, String action, String paymentId, String actor, String actorName, String actorRole, String reason,
                  boolean unmasked, String fingerprint, Instant at);
}
