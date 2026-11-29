package com.horus.bap.paymentprocess.application.service;

import com.horus.bap.paymentprocess.application.port.in.EligibilitySteps;
import com.horus.bap.paymentprocess.application.port.out.CustomerGateway;
import com.horus.bap.paymentprocess.application.port.out.CustomerGateway.PartyFacts;
import com.horus.bap.paymentprocess.application.port.out.LimitDecisionLookup;
import com.horus.bap.paymentprocess.domain.model.StageDecision;
import com.horus.bap.paymentprocess.domain.model.SubprocessResult;
import java.util.List;
import java.util.Map;

/** Coordinates customer party lookup and canonical result assembly for {@code pay-eligibility-v1}. */
public class EligibilityService implements EligibilitySteps {

    private final CustomerGateway customers;
    private final LimitDecisionLookup decisions;

    public EligibilityService(CustomerGateway customers, LimitDecisionLookup decisions) {
        this.customers = customers;
        this.decisions = decisions;
    }

    @Override
    public PartyFactsView fetchPartyFacts(String tenantId, String partyId, String requestedChannel) {
        return customers.partyFacts(tenantId, partyId)
                .map(facts -> toView(facts, requestedChannel))
                .orElseGet(PartyFactsView::notFound);
    }

    @Override
    public SubprocessResult buildEligibilityResult(String tenantId, boolean found, String decisionId,
                                                   String outcome, String reasonCode, String segment, String kycState) {
        if (!found) {
            return SubprocessResult.refused("REFUSED", "CUSTOMER_NOT_ELIGIBLE", List.of(), Map.of());
        }
        List<StageDecision> applied = decisionId == null || decisionId.isBlank()
                ? List.of()
                : decisions.byDecisionId(tenantId, decisionId)
                        .map(d -> List.of(new StageDecision(d.ruleSet(), d.ruleSetVersion(), d.ruleId())))
                        .orElse(List.of());
        Map<String, Object> facts = Map.of(
                "segment", nonNull(segment),
                "kycState", nonNull(kycState));
        if ("ELIGIBLE".equals(outcome)) {
            return SubprocessResult.ok("ELIGIBLE", applied, facts);
        }
        String code = reasonCode == null || reasonCode.isBlank() ? "CUSTOMER_NOT_ELIGIBLE" : reasonCode;
        return SubprocessResult.refused("REFUSED", code, applied, facts);
    }

    private static PartyFactsView toView(PartyFacts facts, String requestedChannel) {
        String effectiveChannel = resolveChannel(requestedChannel, facts.channel());
        return new PartyFactsView(
                true,
                nonNull(facts.partyId()),
                nonNull(facts.fullName()),
                nonNull(facts.status()),
                nonNull(facts.kycState()),
                nonNull(facts.segment()),
                facts.restricted(),
                nonNull(facts.channel()),
                effectiveChannel);
    }

    private static String resolveChannel(String requestedChannel, String enrolledChannel) {
        if ("UNENROLLED".equals(requestedChannel) || "UNENROLLED".equals(enrolledChannel)) {
            return "UNENROLLED";
        }
        if (requestedChannel != null && !requestedChannel.isBlank()) {
            return requestedChannel;
        }
        return nonNull(enrolledChannel);
    }

    private static String nonNull(String value) {
        return value == null ? "" : value;
    }
}
