package com.horus.bap.payments.application.port.in;

import com.horus.bap.payments.domain.model.CustomerLookup;

/** Finds the customer an operator wants to block, by number (#666, D-151). */
public interface BlockCustomerUseCase {

    /**
     * Reads the customer's name, masks it and records who asked, whatever the answer. It calls the customer service, so never call it
     * inside a database transaction.
     */
    CustomerLookup lookUp(String tenantId, String partyId, String actor);
}
