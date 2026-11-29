package com.horus.bap.payments.application.port.in;

import com.horus.bap.commons.money.Money;
import com.horus.bap.payments.domain.model.PaymentOrder;

public interface OrderUseCase {

    record Create(String tenantId, String paymentId, String paymentType, String partyId, String debtorAccountId,
                  String creditorAccountId, Money amount, String remittanceInformation, String endToEndId, String uetr,
                  String correlationId) {
    }

    /** The order as stored plus the party's projected daily total with this order in it. */
    record Created(PaymentOrder order, Money projectedDailyTotal) {
    }

    Created create(Create command);

    Created complete(String tenantId, String paymentId, String holdId, String journalId, String correlationId);

    Created reject(String tenantId, String paymentId, String reasonCode, String reasonMessage, String correlationId);

    Created requestAuthorisation(String tenantId, String paymentId, String correlationId);

    Created authorise(String tenantId, String paymentId, String authorisationRef, String authMethod, String correlationId);

    Created get(String tenantId, String paymentId);
}
