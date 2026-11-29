package com.horus.bap.paymentprocess.application.port.in;

import com.horus.bap.paymentprocess.domain.model.SubprocessResult;
import java.util.LinkedHashMap;
import java.util.Map;

/** Application steps supporting the {@code pay-eligibility-v1} subprocess. */
public interface EligibilitySteps {

    /** Flattened customer facts returned into the eligibility subprocess instance. */
    record PartyFactsView(boolean found, String partyId, String fullName, String status, String kycState,
                          String segment, boolean restricted, String channel, String effectiveChannel) {

        public static PartyFactsView notFound() {
            return new PartyFactsView(false, "", "", "", "", "", false, "", "");
        }

        public Map<String, Object> toMap() {
            Map<String, Object> out = new LinkedHashMap<>();
            out.put("found", found);
            out.put("partyId", partyId);
            out.put("fullName", fullName);
            out.put("status", status);
            out.put("kycState", kycState);
            out.put("segment", segment);
            out.put("restricted", restricted);
            out.put("channel", channel);
            out.put("effectiveChannel", effectiveChannel);
            return Map.copyOf(out);
        }
    }

    /** Fetches customer payment facts, returning {@link PartyFactsView#notFound()} when the party is unknown. */
    PartyFactsView fetchPartyFacts(String tenantId, String partyId, String requestedChannel);

    /** Builds the canonical {@link SubprocessResult} from party lookup state and evaluated eligibility rules. */
    SubprocessResult buildEligibilityResult(String tenantId, boolean found, String decisionId,
                                            String outcome, String reasonCode, String segment, String kycState);
}
