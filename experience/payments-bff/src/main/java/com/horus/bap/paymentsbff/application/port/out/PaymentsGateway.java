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

    /** Payment type of the bank profile to its state now for the tenant (#191): available or not, and the PayNow kinds it takes (#682). */
    java.util.Map<String, com.horus.bap.paymentsbff.domain.model.PaymentTypeStatus> listPaymentTypes(String tenantId, String partyId);

    List<FastParticipant> listParticipants(String tenantId, String partyId, Boolean active);

    List<com.horus.bap.paymentsbff.domain.model.Biller> listBillers(String tenantId, String partyId);

    /** Throws {@code ProblemException} 422 BILLER_REFERENCE_INVALID when the reference does not fit the biller. */
    void checkBillReference(String tenantId, String partyId, String billerCode, String reference);

    /**
     * The hub's reference of the customer's own settled payment, read from the payment order (#597). Empty when the order has none yet,
     * is not the customer's, or payments cannot be asked: the reference is a detail of the read, never a reason to fail it.
     */
    Optional<String> hubReference(String tenantId, String partyId, String paymentId);

    /** Empty when payments answers 204: the processor returned nothing for this customer. */
    Optional<com.horus.bap.paymentsbff.domain.model.BillerFigures> readBillerFigures(String tenantId, String partyId, String billerCode, String reference);
}
