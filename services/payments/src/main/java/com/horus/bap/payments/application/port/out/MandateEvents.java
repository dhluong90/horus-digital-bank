package com.horus.bap.payments.application.port.out;

import com.horus.bap.commons.money.Money;
import com.horus.bap.payments.domain.model.Mandate;
import com.horus.bap.payments.domain.model.MandateDebit;

/**
 * The audit trail and the alerts of mandate changes, appended to the outbox in the transaction of the change. They name the
 * organisation and the bank's party id, never the customer's name, and never the customer's reference with the biller.
 */
public interface MandateEvents {

    /** {@code authorisationRef} is the iam challenge id of the customer's step-up; null where none was asked. */
    void approved(String tenantId, Mandate mandate, String authorisationRef, String correlationId);

    void rejected(String tenantId, Mandate mandate, String correlationId);

    void limitChanged(String tenantId, Mandate mandate, Money previous, String authorisationRef, String correlationId);

    void cancelled(String tenantId, Mandate mandate, String authorisationRef, String correlationId);

    /** A biller asked the customer for a direct debit: the alert "a request waits". */
    void requested(String tenantId, Mandate mandate, String correlationId);

    /** The biller or the bank ended the mandate, or the request lapsed. {@code endedBy} is BILLER, BANK or EXPIRY. */
    void ended(String tenantId, Mandate mandate, String endedBy, String correlationId);

    /** The hub took or refused one collection: the alert "a debit was taken" or "a debit was refused". */
    void debitAdvised(MandateDebit debit, String correlationId);
}
