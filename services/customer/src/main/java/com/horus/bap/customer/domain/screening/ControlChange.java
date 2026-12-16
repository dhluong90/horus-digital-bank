package com.horus.bap.customer.domain.screening;

import java.time.Instant;
import java.util.function.UnaryOperator;

/**
 * A maker-checker proposal. Tenant, party, maker, action, reason, case and case version are fixed at PENDING. The content hash is a keyed
 * seal over them (the key comes from the secret store), so a writer without the key cannot change the maker or the reason and
 * recompute it.
 */
public record ControlChange(String tenantId, String changeId, String caseId, long caseVersion, String partyId, Action action,
                            String reason, String contentHash, Status status, String makerId, String checkerId,
                            String decisionReason, Instant proposedAt, Instant decidedAt) {

    public enum Status { PENDING, APPROVED, REJECTED }

    public static ControlChange propose(String tenantId, String changeId, String caseId, long caseVersion, String partyId, Action action,
                                        String reason, String makerId, Instant now, UnaryOperator<String> seal) {
        return new ControlChange(tenantId, changeId, caseId, caseVersion, partyId, action, reason,
                seal.apply(canonical(tenantId, caseId, caseVersion, partyId, action, reason, makerId)), Status.PENDING, makerId, null, null, now,
                null);
    }

    /** The text the seal covers: every field the checker relies on. */
    public static String canonical(String tenantId, String caseId, long caseVersion, String partyId, Action action, String reason,
                                   String makerId) {
        return String.join("\n", tenantId, caseId, Long.toString(caseVersion), partyId, action.name(), makerId, reason);
    }

    public boolean intact(UnaryOperator<String> seal) {
        return contentHash.equals(seal.apply(canonical(tenantId, caseId, caseVersion, partyId, action, reason, makerId)));
    }

    public ControlChange decided(Status next, String checker, String why, Instant now) {
        return new ControlChange(tenantId, changeId, caseId, caseVersion, partyId, action, reason, contentHash, next, makerId, checker,
                why, proposedAt, now);
    }
}
