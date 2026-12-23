package com.horus.bap.payments.application.port.in;

import com.horus.bap.payments.domain.model.Mandate;
import com.horus.bap.payments.domain.model.MandateDebit;

/** What the hub tells {@code payments} about mandates ({@code payment-hub.mandate.*} and {@code payment-hub.debit.advised} events). */
public interface MandateNoticeUseCase {

    /** A biller asked the customer for a direct debit. @return false for an event seen before */
    boolean requested(String tenantId, String eventId, Mandate mandate);

    /** The mandate changed at the hub. Only a change the customer did not make here (BILLER, BANK, EXPIRY) is an alert. @return false for a duplicate */
    boolean changed(String tenantId, String eventId, Mandate mandate, String change, String changedBy);

    /** One collection was taken or refused. @return false for an event seen before */
    boolean debitAdvised(String eventId, MandateDebit debit);
}
