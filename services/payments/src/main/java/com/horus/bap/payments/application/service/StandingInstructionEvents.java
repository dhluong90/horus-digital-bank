package com.horus.bap.payments.application.service;

import com.horus.bap.payments.domain.model.v2.StandingInstruction;
import java.util.LinkedHashMap;
import java.util.Map;

/** The payload of a standing-instruction event: the plan without who it pays (AP-20). */
final class StandingInstructionEvents {

    private StandingInstructionEvents() {
    }

    static Map<String, Object> data(StandingInstruction s, Map<String, Object> extra) {
        Map<String, Object> d = new LinkedHashMap<>();
        d.put("instructionId", s.instructionId());
        d.put("partyId", s.partyId());
        d.put("paymentType", s.paymentType());
        d.put("status", s.status().name());
        d.put("amount", Map.of("currency", s.amount().currency().getCurrencyCode(), "amountMinor", s.amount().minorUnits()));
        d.put("frequency", s.recurrence().frequency().name());
        d.put("interval", s.recurrence().interval());
        d.put("nextOccurrence", s.nextOccurrence());
        if (s.nextRun() != null) {
            d.put("nextRun", s.nextRun().toString());
        }
        if (extra != null) {
            d.putAll(extra);
        }
        return d;
    }
}
