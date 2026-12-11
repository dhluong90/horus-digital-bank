package com.horus.bap.customer.application.port.in;

/** Whether a mobile number or NRIC is the party's own, for PayNow registration (#295). */
public interface ProxyOwnershipUseCase {

    /**
     * @param proxyType MOBILE or NRIC
     * @throws com.horus.bap.customer.application.service.NotFound PARTY_NOT_FOUND when the party is unknown in this tenant
     */
    boolean owns(String tenantId, String partyId, String proxyType, String proxyValue);
}
