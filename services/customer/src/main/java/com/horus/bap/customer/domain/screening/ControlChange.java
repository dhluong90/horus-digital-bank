package com.horus.bap.customer.domain.screening;

import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.time.Instant;
import java.util.HexFormat;

/**
 * A maker-checker proposal. Action, reason, case and case version are fixed at PENDING; the hash proves they were not changed.
 */
public record ControlChange(String tenantId, String changeId, String caseId, long caseVersion, String partyId, Action action,
                            String reason, String contentHash, Status status, String makerId, String checkerId,
                            String decisionReason, Instant proposedAt, Instant decidedAt) {

    public enum Status { PENDING, APPROVED, REJECTED }

    public static ControlChange propose(String tenantId, String changeId, String caseId, long caseVersion, String partyId, Action action,
                                        String reason, String makerId, Instant now) {
        return new ControlChange(tenantId, changeId, caseId, caseVersion, partyId, action, reason,
                hash(caseId, caseVersion, action, reason), Status.PENDING, makerId, null, null, now, null);
    }

    public static String hash(String caseId, long caseVersion, Action action, String reason) {
        try {
            String text = caseId + '\n' + caseVersion + '\n' + action + '\n' + reason;
            return HexFormat.of().formatHex(MessageDigest.getInstance("SHA-256").digest(text.getBytes(StandardCharsets.UTF_8)));
        } catch (NoSuchAlgorithmException e) {
            throw new IllegalStateException(e);
        }
    }

    public boolean intact() {
        return contentHash.equals(hash(caseId, caseVersion, action, reason));
    }

    public ControlChange decided(Status next, String checker, String why, Instant now) {
        return new ControlChange(tenantId, changeId, caseId, caseVersion, partyId, action, reason, contentHash, next, makerId, checker,
                why, proposedAt, now);
    }
}
