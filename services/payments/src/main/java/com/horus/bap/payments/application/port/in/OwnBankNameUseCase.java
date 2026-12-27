package com.horus.bap.payments.application.port.in;

/** The holder's name of a payable account at this bank, so a customer can confirm who gets the money (#370). */
public interface OwnBankNameUseCase {

    /**
     * Spends one unit of the party's lookup budget, then reads the account from the core. Throws
     * {@code ProxyLookupRateLimited} when the budget is used and {@code OwnBankNameUnavailable} for an unknown, closed,
     * credit-blocked or nameless account, with no way to tell them apart.
     */
    HolderName holderName(String tenantId, String partyId, String accountId);

    /**
     * The holder's full name, for the bank's own screening and the order (#744): from the name check this customer made for this account
     * while it counts. Without one, a payee the bank knows ({@code knownAs}, decided by the calling service from the bank's
     * records; null for any other) is read from the core now; anyone else gets {@code NameCheckRequired}. An account that cannot be
     * paid is {@code OwnBankNameUnavailable}; a core that does not answer is {@code CoreUnavailable}, never a refusal.
     */
    RegisteredName registeredName(String tenantId, String partyId, String accountId, KnownAs knownAs);

    /** Why the bank knows a payee without a name check: the customer saved it, or a plan of the customer pays it. Each has its own ceiling. */
    enum KnownAs { SAVED_PAYEE, PLAN }

    /** The account and the holder's full name. For a service only; {@code toString} omits the name. */
    record RegisteredName(String accountId, String registeredName) {
        @Override
        public String toString() {
            return "RegisteredName[accountId=" + accountId + "]";
        }
    }

    /** The account and the holder name, masked: the full name never leaves the service. The name is personal data: {@code toString} omits it. */
    record HolderName(String accountId, String holderName) {
        @Override
        public String toString() {
            return "HolderName[accountId=" + accountId + "]";
        }
    }
}
