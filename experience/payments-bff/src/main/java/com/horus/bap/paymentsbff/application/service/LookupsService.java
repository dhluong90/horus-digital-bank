package com.horus.bap.paymentsbff.application.service;

import com.horus.bap.commons.web.ProblemException;
import com.horus.bap.paymentsbff.application.port.in.LookupsUseCase;
import com.horus.bap.paymentsbff.application.port.out.PaymentsGateway;
import com.horus.bap.paymentsbff.domain.model.FastParticipant;
import com.horus.bap.paymentsbff.domain.model.OwnBankName;
import com.horus.bap.paymentsbff.domain.model.ProxyLookup;
import java.util.List;

/** Name checks for the app. The party is always the caller; a lookup of another customer is "not found". */
public class LookupsService implements LookupsUseCase {

    private final PaymentsGateway payments;

    public LookupsService(PaymentsGateway payments) {
        this.payments = payments;
    }

    @Override
    public ProxyLookup lookup(String tenantId, String customerId, String idempotencyKey, String method, String value, String qrPayload) {
        return payments.createLookup(tenantId, customerId, idempotencyKey, method, value, qrPayload);
    }

    @Override
    public ProxyLookup confirm(String tenantId, String customerId, String idempotencyKey, String lookupId) {
        boolean mine = payments.findLookup(tenantId, customerId, lookupId).map(l -> customerId.equals(l.partyId())).orElse(false);
        if (!mine) {
            throw ProblemException.notFound("PROXY_LOOKUP_NOT_FOUND", "There is no name check like this for you. Check the name again.");
        }
        return payments.confirmLookup(tenantId, customerId, idempotencyKey, lookupId);
    }

    @Override
    public OwnBankName ownBankName(String tenantId, String customerId, String accountNumber) {
        return payments.ownBankName(tenantId, customerId, accountNumber);
    }

    @Override
    public List<FastParticipant> participants(String tenantId, String customerId, Boolean active) {
        return payments.listParticipants(tenantId, customerId, active);
    }
}
