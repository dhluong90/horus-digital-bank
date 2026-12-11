package com.horus.bap.payments.application.port.out;

import java.time.Instant;

/** The scheme's proxy directory through {@code payment-hub-acl}: link and unlink a customer's PayNow proxy. Called outside any transaction. */
public interface ProxyRegistry {

    /** The hub's answer to a link request; the proxy value is personal data and implementations never log it. */
    sealed interface RegisterOutcome permits Registered, RegisterRefused {
    }

    record Registered(String hubRegistrationId, String maskedName, Instant registeredAt) implements RegisterOutcome {
    }

    /** {@code code} is the hub's, for example PROXY_ALREADY_REGISTERED or PROXY_REGISTERED_AT_OTHER_BANK. */
    record RegisterRefused(String code) implements RegisterOutcome {
    }

    /**
     * @param idempotencyKey the key of the customer's call; the same key with the same body answers the first result
     * @throws PaymentHub.HubDown when the hub or the ACL is unavailable or does not answer in time
     */
    RegisterOutcome register(String tenantId, String idempotencyKey, String customerId, String accountId, String accountHolderName,
                             String proxyType, String proxyValue);

    /**
     * Unlinks a proxy. A hub that no longer knows the registration counts as removed.
     *
     * @throws PaymentHub.HubDown when the hub or the ACL is unavailable or does not answer in time
     */
    void remove(String tenantId, String idempotencyKey, String customerId, String hubRegistrationId);
}
