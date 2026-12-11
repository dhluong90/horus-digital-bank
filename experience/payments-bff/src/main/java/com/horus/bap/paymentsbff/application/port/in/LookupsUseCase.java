package com.horus.bap.paymentsbff.application.port.in;

import com.horus.bap.paymentsbff.domain.model.FastParticipant;
import com.horus.bap.paymentsbff.domain.model.ProxyLookup;
import java.util.List;

public interface LookupsUseCase {

    ProxyLookup lookup(String tenantId, String customerId, String idempotencyKey, String method, String value, String qrPayload);

    /** Fails with {@link com.horus.bap.commons.web.ProblemException} 404 when the lookup is not the caller's. */
    ProxyLookup confirm(String tenantId, String customerId, String idempotencyKey, String lookupId);

    List<FastParticipant> participants(String tenantId, String customerId, Boolean active);
}
