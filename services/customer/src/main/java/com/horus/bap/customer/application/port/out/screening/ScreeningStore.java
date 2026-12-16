package com.horus.bap.customer.application.port.out.screening;

import com.horus.bap.customer.domain.screening.ControlChange;
import com.horus.bap.customer.domain.screening.Hold;
import com.horus.bap.customer.domain.screening.Projection;
import com.horus.bap.customer.domain.screening.ScreeningCase;
import java.time.Instant;
import java.util.List;
import java.util.Map;
import java.util.Optional;

/**
 * Persistence of the screening module. Every method takes the tenant and every query filters on it. The {@code lock*} methods
 * are {@code SELECT ... FOR UPDATE} and must run inside the caller's transaction; the lock order is proposal, case, party.
 */
public interface ScreeningStore {

    /** What an audit row says beyond who, what and when: the party and case it concerns and what the maker and checker wrote. */
    record Detail(String partyId, String caseId, String contentHash, String reason, String decisionReason, String correlationId) {

        public static final Detail NONE = new Detail(null, null, null, null, null, null);

        public Detail withCorrelation(String id) {
            return new Detail(partyId, caseId, contentHash, reason, decisionReason, id);
        }
    }

    /** One row of the append-only control audit. */
    record AuditEntry(String tenantId, String auditId, String actor, String actorType, String event, String subjectType,
                      String subjectId, String runId, Map<String, String> listVersions, String reasonCode, Instant at,
                      Map<String, Object> before, Map<String, Object> after, Detail detail) {
    }

    /** Locks the party row; answers its lifecycle status. */
    Optional<String> lockParty(String tenantId, String partyId);

    Optional<ScreeningCase> findLiveCase(String tenantId, String partyId, String listId, String entryId);

    Optional<ScreeningCase> lockCase(String tenantId, String caseId);

    Optional<ScreeningCase> readCase(String tenantId, String caseId);

    List<ScreeningCase> casesByStatus(String tenantId, String status);

    void insertCase(ScreeningCase c);

    void updateCase(ScreeningCase c);

    List<Hold> activeHolds(String tenantId, String partyId);

    void insertHold(String tenantId, Hold hold, String actorType, String placedBy, Instant at);

    void releaseHold(String tenantId, String holdId, String releasedBy, Instant at);

    /** Writes cus_party.restricted and cus_party.status. The only writer of those columns. */
    void writeProjection(String tenantId, String partyId, Projection projection);

    void insertChange(ControlChange change);

    Optional<ControlChange> lockChange(String tenantId, String changeId);

    Optional<ControlChange> readChange(String tenantId, String changeId);

    boolean hasPendingChange(String tenantId, String caseId);

    void updateChange(ControlChange change);

    void appendAudit(AuditEntry entry);
}
