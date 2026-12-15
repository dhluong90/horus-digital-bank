package com.horus.bap.paymentsbff.application.port.out;

/**
 * Swaps the customer's access token for a short-lived token for one downstream service (RFC 8693, ADR-0011). There is no cache
 * and no fallback: when the exchange fails, nothing is called with another token. The returned token is never logged or stored.
 */
public interface TokenExchange {

    /** A token for the start call, carrying the customer's id and tenant. */
    String exchange(String customerAccessToken);

    /** A token for another call of the same service, asking for exactly {@code scope} (and no other). Same rules: no cache, no fallback. */
    String exchange(String customerAccessToken, String scope);

    /** The identity provider refused: the subject token, the client or the policy was not accepted. Retrying will not help. */
    class Refused extends RuntimeException {
        public Refused(String errorCode) {
            super("token exchange refused: " + errorCode);
        }
    }

    /** The identity provider could not be reached in time, or failed. The same request may be tried again shortly. */
    class Unavailable extends RuntimeException {
        public Unavailable(String message, Throwable cause) {
            super(message, cause);
        }
    }
}
