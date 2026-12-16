package com.horus.bap.paymentsbff.application.port.out;

import com.horus.bap.paymentsbff.domain.model.FastParticipant;
import com.horus.bap.paymentsbff.domain.model.OwnBankName;
import com.horus.bap.paymentsbff.domain.model.ProxyLookup;
import java.util.List;
import java.util.Optional;

/** The payments service: name checks and the FAST bank list. Called with this service's token and the customer named in a verified header (#48). */
public interface PaymentsGateway {

    /** Resolve mode only; exactly one of value and qrPayload is set. The party is the caller, never taken from the request. */
    ProxyLookup createLookup(String tenantId, String partyId, String idempotencyKey, String method, String value, String qrPayload);

    Optional<ProxyLookup> findLookup(String tenantId, String partyId, String lookupId);

    ProxyLookup confirmLookup(String tenantId, String partyId, String idempotencyKey, String lookupId);

    /** The holder's name of a payable account at this bank. Refused with code ACCOUNT_NAME_UNAVAILABLE when none can be shown. */
    OwnBankName ownBankName(String tenantId, String partyId, String accountNumber);

    /** Payment type of the bank profile to whether it is available now for the tenant (#191). */
    java.util.Map<String, Boolean> listPaymentTypes(String tenantId, String partyId);

    List<FastParticipant> listParticipants(String tenantId, String partyId, Boolean active);
}
