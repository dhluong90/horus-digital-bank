package com.horus.bap.payments.application.port.out;

import com.horus.bap.commons.money.Money;
import com.horus.bap.payments.domain.model.Mandate;
import java.util.List;
import java.util.Optional;

/**
 * GIRO mandates through {@code payment-hub-acl} (libs/adapter-sdk/api/payment-hub-acl.yaml 1.1.0). The hub owns them; this port
 * is the only way {@code payments} reads or changes one. Called outside any transaction, always with the customer taken from
 * the authenticated session. A mandate of another customer or tenant is "missing", as an unknown one is.
 *
 * <p>Every call may throw {@link PaymentHub.HubDown} (nothing reached the hub, so nothing changed) or {@link PaymentHub.HubTimeout}
 * (a write may or may not have happened: read the mandate before it is repeated with the same key).
 */
public interface MandateHub {

    /** The customer's mandates in every status, newest request first. */
    List<Mandate> list(String tenantId, String customerId);

    Optional<Mandate> get(String tenantId, String customerId, String mandateId);

    Outcome approve(String tenantId, String idempotencyKey, String customerId, String mandateId, Money perDebitLimit);

    /** @param stepUpReference the id of the step-up verified for a raise; null for a lower limit */
    Outcome setLimit(String tenantId, String idempotencyKey, String customerId, String mandateId, Money perDebitLimit,
                     String stepUpReference);

    Outcome reject(String tenantId, String idempotencyKey, String customerId, String mandateId);

    Outcome cancel(String tenantId, String idempotencyKey, String customerId, String mandateId);

    sealed interface Outcome permits Changed, Missing, Refused {
    }

    /** The hub did it, or it had already been done; this is the mandate as the hub now holds it. */
    record Changed(Mandate mandate) implements Outcome {
    }

    /** Unknown, of another tenant or of another customer: all one answer, so no id is confirmed to exist. */
    record Missing() implements Outcome {
    }

    /** {@code code} is the hub's: MANDATE_STATE_CONFLICT, MANDATE_REQUEST_EXPIRED or MANDATE_LIMIT_EXCEEDS_REQUEST. */
    record Refused(String code) implements Outcome {
    }
}
