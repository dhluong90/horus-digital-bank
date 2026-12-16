package com.horus.bap.customer.domain.screening;

import java.time.Instant;
import java.util.Map;

/**
 * A compliance record of one match of a party against one list entry. {@code version} moves on every change, so a proposal
 * bound to an older version is refused (CASE_CHANGED). The case never leaves the compliance API.
 */
public record ScreeningCase(String tenantId, String caseId, String partyId, String listId, String entryId, String entryVersion,
                            CaseStatus status, int score, HitClass hitClass, String runId, Map<String, String> listVersions,
                            String lastSeenRunId, long version, Instant openedAt, Instant updatedAt) {

    public ScreeningCase {
        listVersions = Map.copyOf(listVersions);
    }

    public static ScreeningCase open(String tenantId, String caseId, Hit hit, Instant now) {
        return new ScreeningCase(tenantId, caseId, hit.partyId(), hit.listId(), hit.entryId(), hit.entryVersion(), CaseStatus.OPEN,
                hit.score(), hit.hitClass(), hit.runId(), hit.listVersions(), hit.runId(), 1, now, now);
    }

    public ScreeningCase withStatus(CaseStatus next, Instant now) {
        return new ScreeningCase(tenantId, caseId, partyId, listId, entryId, entryVersion, next, score, hitClass, runId, listVersions,
                lastSeenRunId, version + 1, openedAt, now);
    }

    /** A later run saw the case again: the run, entry version, score and class are the newest answer. */
    public ScreeningCase seenBy(Hit hit, CaseStatus next, Instant now) {
        return new ScreeningCase(tenantId, caseId, partyId, listId, entryId, hit.entryVersion(), next, hit.score(), hit.hitClass(),
                hit.runId(), hit.listVersions(), hit.runId(), version + 1, openedAt, now);
    }

    public boolean closedForNewMatches() {
        return status == CaseStatus.CLOSED;
    }
}
