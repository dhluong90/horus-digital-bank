package com.horus.bap.payments.application.port.in;

import com.horus.bap.payments.domain.model.ProxyLookup;
import com.horus.bap.payments.domain.model.QrFacts;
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
        String hubLookupId,
        QrFacts qr,
        String payeeNameRegistered
    ) {
        public Create(String tenantId, String lookupId, String partyId, String method, String proxyType, String proxyValue,
                      String bankCode, String accountNumber, String payeeNameMasked, boolean onUs, Instant expiresAt,
                      String hubLookupId) {
            this(tenantId, lookupId, partyId, method, proxyType, proxyValue, bankCode, accountNumber, payeeNameMasked, onUs,
                expiresAt, hubLookupId, null, null);
        }

        public Create(String tenantId, String lookupId, String partyId, String method, String proxyType, String proxyValue,
                      String bankCode, String accountNumber, String payeeNameMasked, boolean onUs, Instant expiresAt,
                      String hubLookupId, QrFacts qr) {
            this(tenantId, lookupId, partyId, method, proxyType, proxyValue, bankCode, accountNumber, payeeNameMasked, onUs,
                expiresAt, hubLookupId, qr, null);
        }
    }

    /** The destination the hub resolved for a resolve-mode lookup; kept in {@code payments}, never returned as such (#292). */
    record Resolution(String method, String proxyType, String hubLookupId, String maskedName, String bankCode, boolean onUs,
                      Instant expiresAt, String registeredName) {
        public Resolution(String method, String proxyType, String hubLookupId, String maskedName, String bankCode, boolean onUs,
                          Instant expiresAt) {
            this(method, proxyType, hubLookupId, maskedName, bankCode, onUs, expiresAt, null);
        }

        @Override
        public String toString() {
            return "Resolution[method=" + method + ", proxyType=" + proxyType + ", bankCode=" + bankCode + "]";
        }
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

    /** Counts one name read for a payee the bank knows, against the tenant's ceiling for saved payees or for plans (#744). @throws ProxyLookupRateLimited above it */
    void spendKnownPayeeRead(String tenantId, OwnBankNameUseCase.KnownAs knownAs);

    /**
     * Counts one submit-time re-check of the proxy payee of an order (#384). The count is kept per order for good, in the
     * budget store, so it does not reset with a window.
     *
     * @return false when the order has used its configured number of re-checks; the caller then refuses without calling the hub
     */
    boolean spendRecheck(String tenantId, String paymentId);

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

    /** A resolved SGQR: the proxy lookup of its payload and what the QR fixed (#293). */
    record QrResolution(Resolution resolution, QrFacts qr, String proxyValue) {
    }

    /**
     * Decodes an SGQR payload and resolves the proxy in it through the method that the QR method's {@code resolveWith} map names for
     * the proxy type found (#293). Spend the budget first. The merchant name, amount and reference of the QR are kept as facts, never
     * as a name check: the registered name comes from the hub.
     *
     * @throws com.horus.bap.payments.domain.model.qr.QrPayloadInvalid                            the payload does not decode
     * @throws com.horus.bap.payments.application.service.PaymentMethodUnknown                   the method is not a QR method
     * @throws com.horus.bap.payments.application.service.QrProxyTypeUnsupported                 the proxy type has no entry in {@code resolveWith}
     * @throws com.horus.bap.payments.application.service.QrExpired                              the QR's expiry date has passed
     * @throws com.horus.bap.payments.application.service.ProxyNotFound                          as for {@link #resolve}
     */
    QrResolution resolveQr(String tenantId, String method, String payload);

    /**
     * Whether an order's {@code qrPayload} is the one the lookup was made from: it decodes to the same proxy, merchant name, amount
     * and reference the lookup kept (#293). A lookup that did not come from a QR never matches.
     *
     * @throws com.horus.bap.payments.domain.model.qr.QrPayloadInvalid the payload does not decode
     */
    boolean qrMatches(ProxyLookup lookup, String payload);

    /** Whether a bank code is one of this bank's own ({@code payments.proxy-lookup.on-us-bank-codes}), in any case. */
    boolean ownBank(Object bankCode);
}
