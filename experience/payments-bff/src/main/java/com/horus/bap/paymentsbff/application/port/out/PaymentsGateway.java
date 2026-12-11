package com.horus.bap.paymentsbff.application.port.out;

import com.horus.bap.paymentsbff.domain.model.FastParticipant;
import com.horus.bap.paymentsbff.domain.model.ProxyLookup;
import java.util.List;
import java.util.Optional;

/** The payments service: name checks and the FAST bank list. Called with this service's token and the customer named in a verified header (#48). */
public interface PaymentsGateway {

    /** Resolve mode only; exactly one of value and qrPayload is set. The party is the caller, never taken from the request. */
    ProxyLookup createLookup(String tenantId, String partyId, String idempotencyKey, String method, String value, String qrPayload);

    Optional<ProxyLookup> findLookup(String tenantId, String partyId, String lookupId);

    ProxyLookup confirmLookup(String tenantId, String partyId, String idempotencyKey, String lookupId);

    List<FastParticipant> listParticipants(String tenantId, String partyId, Boolean active);

    /** The creditor of a stored order: the account number and, for another bank, its code. Never returned to the app. */
    record OrderCreditor(String accountNumber, String bankCode) {
        @Override
        public String toString() {
            return "OrderCreditor[bankCode=" + bankCode + "]";
        }
    }

    /** Empty when payments has no such order or its creditor is not an account (this channel pays accounts only). */
    Optional<OrderCreditor> findOrderCreditor(String tenantId, String partyId, String paymentId);
}
