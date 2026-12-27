package com.horus.bap.payments.application.port.in;

import com.horus.bap.payments.domain.model.ops.OpsActor;
import java.time.Instant;
import java.util.List;
import java.util.Map;

/**
 * Search a payment and see every step (#329). Search is tenant-scoped with cursor pages. The trace lists, in time order, the order's
 * process steps, the rule decisions with rule set and version, the hub calls and answers, and the audit events. Opening a trace and
 * exporting its evidence are audited with the person, the role and, for an export, the reason (D-128).
 */
public interface TraceUseCase {

    record SearchQuery(String partyId, String reference, Long amountMinor, String currency, Instant from, Instant to, String status) {
    }

    /** One search hit. Names are masked here: the search never shows a full name. */
    record Hit(String paymentId, String paymentType, String partyId, String status, String currency, long amountMinor, String endToEndId,
               String hubReference, String debtorName, String creditorName, Instant createdAt, String repairCaseId) {
    }

    /** One step of the trace. {@code kind} is PROCESS, RULE, HUB or AUDIT; {@code detail} holds the rule set and version for a rule step. */
    record Step(Instant at, String kind, String title, String actor, Map<String, Object> detail) {
    }

    record Trace(String paymentId, String status, String currency, long amountMinor, String hubReference, List<Step> steps) {
    }

    /** The evidence file of one payment: the notice that it is internal, the trace, who exported it and why, and a fingerprint of the content. */
    record Evidence(String fileName, String notice, String paymentId, Instant exportedAt, String exportedBy, String exportedByRole,
                    String reason, boolean unmasked, Trace trace, String fingerprint) {
    }

    /** A rule decision as the process that took it reports it. */
    record RuleDecision(String tenantId, String paymentId, String decisionKey, String stage, String ruleSet, int ruleSetVersion,
                        String ruleId, String outcome, String summary, Instant publishedAt, Instant decidedAt) {
    }

    Paged<Hit> search(String tenantId, SearchQuery query, String cursor, int limit);

    /** Audited as OPENED_TRACE. 404 for a payment of another tenant. */
    Trace trace(String tenantId, String paymentId, OpsActor actor);

    /** Needs a reason; unmasked names need a checker. Audited with the fingerprint. */
    Evidence exportEvidence(String tenantId, String paymentId, OpsActor actor, String reason, boolean unmasked);

    /** The process records a rule decision once per key; a repeat returns false. */
    boolean recordDecision(RuleDecision decision);
}
