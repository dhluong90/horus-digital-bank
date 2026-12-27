package com.horus.bap.payments.application.port.out;

import com.horus.bap.payments.domain.model.CustomerLookup;
import java.time.Instant;

/** Append-only record of who looked up which customer number (#666). It never takes a name. */
public interface CustomerLookupAudit {

    void record(String tenantId, String auditId, String partyId, String actor, CustomerLookup.Outcome outcome, Instant at);
}
