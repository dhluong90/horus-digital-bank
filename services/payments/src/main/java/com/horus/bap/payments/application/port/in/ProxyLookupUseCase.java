package com.horus.bap.payments.application.port.in;

import com.horus.bap.payments.domain.model.ProxyLookup;
import java.time.Instant;

/** Store and confirm PayNow proxy lookups (W12). */
public interface ProxyLookupUseCase {

    record Create(
        String tenantId,
        String lookupId,
        String partyId,
        String method,
        String proxyType,
        String proxyValue,
        String bankCode,
        String accountNumber,
        String payeeNameMasked,
        boolean onUs,
        Instant expiresAt,
        String hubLookupId
    ) {
    }

    /** The destination the hub resolved for a resolve-mode lookup; kept in {@code payments}, never returned as such (#292). */
    record Resolution(String method, String proxyType, String hubLookupId, String maskedName, String bankCode, boolean onUs,
                      Instant expiresAt) {
    }

    ProxyLookup create(Create command);

    ProxyLookup get(String tenantId, String lookupId);

    ProxyLookup confirm(String tenantId, String lookupId);

    /**
     * Spends one unit of the party's lookup budget before a lookup runs (#364). The unit stays spent when the lookup then fails.
     *
     * @throws com.horus.bap.payments.application.service.ProxyLookupRateLimited when the budget of the current window is used up
     */
    void spendLookupBudget(String tenantId, String partyId);

    /** When a lookup made now expires, from configuration. */
    Instant defaultExpiry();

    /**
     * The lookup an order quotes, checked against the order's party and the payment type's name-check rule (#364).
     *
     * @throws com.horus.bap.payments.application.service.ProxyLookupMismatch       another party's lookup, or an unknown one
     * @throws com.horus.bap.payments.application.service.NameCheckRequired         the lookup does not count as a name check
     */
    ProxyLookup requireUsable(String tenantId, String lookupId, String orderPartyId, boolean nameCheckRequired);

    /** As above, with the confirmation checked separately: at order creation the lookup may still be pending (#292). */
    ProxyLookup requireUsable(String tenantId, String lookupId, String orderPartyId, boolean nameCheckRequired,
                              boolean confirmedRequired);

    /**
     * Resolves a proxy through the method's directory, outside any transaction (#292). Spend the budget first.
     *
     * @throws com.horus.bap.payments.application.service.PaymentMethodUnknown   the method is not a proxy directory method
     * @throws com.horus.bap.payments.application.service.ProxyNotFound          unknown, or known but not name-checkable
     * @throws com.horus.bap.payments.application.service.ProxyLookupRateLimited the hub's own limit was reached
     */
    Resolution resolve(String tenantId, String method, String value);
}
