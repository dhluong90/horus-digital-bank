package com.horus.bap.customer.application.port.in.screening;

import com.horus.bap.customer.domain.screening.Action;
import com.horus.bap.customer.domain.screening.ControlChange;
import com.horus.bap.customer.domain.screening.Hit;
import com.horus.bap.customer.domain.screening.ScreeningCase;
import java.time.Instant;
import java.util.List;
import java.util.Set;

/** Cases, holds and maker-checker dispositions (ADR-0012). The operator API of a later slice sits on top of this port. */
public interface ScreeningUseCase {

    /** A person, as the authenticated session names them: the subject and the realm roles. Never taken from a request body. */
    record Actor(String id, Set<String> roles) {
    }

    enum Outcome { OPENED, SEEN, REOPENED }

    /** What a run learned from one hit. {@code interimHoldPlaced} is true when this call placed the interim hold. */
    record Opened(String caseId, Outcome outcome, boolean interimHoldPlaced) {
    }

    /** A proposal as the caller sees it. {@code stillHeldBy} counts the holds that keep the party restricted after the decision. */
    record Proposal(String changeId, String caseId, long caseVersion, Action action, String reason, ControlChange.Status status,
                    String makerId, String checkerId, Instant proposedAt, Instant decidedAt, Integer stillHeldBy) {
    }

    /** Called by a re-screening run for one hit, in its own short transaction. Never clears anything. */
    Opened openCase(String tenantId, Hit hit);

    Proposal propose(String tenantId, Actor maker, String caseId, Action action, String reason, String idempotencyKey);

    Proposal approve(String tenantId, Actor checker, String changeId, String idempotencyKey);

    Proposal reject(String tenantId, Actor checker, String changeId, String reason, String idempotencyKey);

    ScreeningCase getCase(String tenantId, String caseId);

    List<ScreeningCase> casesByStatus(String tenantId, String status);
}
