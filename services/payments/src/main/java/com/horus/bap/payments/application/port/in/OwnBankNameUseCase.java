package com.horus.bap.payments.application.port.in;

/** The holder's name of a payable account at this bank, so a customer can confirm who gets the money (#370). */
public interface OwnBankNameUseCase {

    /**
     * Spends one unit of the party's lookup budget, then reads the account from the core. Throws
     * {@code ProxyLookupRateLimited} when the budget is used and {@code OwnBankNameUnavailable} for an unknown, closed,
     * credit-blocked or nameless account, with no way to tell them apart.
     */
    HolderName holderName(String tenantId, String partyId, String accountId);

    /** The account and the holder name, masked: the full name never leaves the service. The name is personal data: {@code toString} omits it. */
    record HolderName(String accountId, String holderName) {
        @Override
        public String toString() {
            return "HolderName[accountId=" + accountId + "]";
        }
    }
}
