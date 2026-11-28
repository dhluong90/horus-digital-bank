package com.horus.bap.paymentprocess.application.port.out;

import com.horus.bap.commons.money.Money;

/** The payments service (order lifecycle). Every call is idempotent on its key. */
public interface PaymentsGateway {

    record NewOrder(String paymentId, String paymentType, String partyId, String debtorAccountId, String creditorAccountId, Money amount,
                    String remittanceInformation, String endToEndId, String uetr) {
    }

    record Order(String paymentId, String status, Money projectedDailyTotal) {
    }

    Order createOrder(String tenantId, String key, NewOrder order);

    Order completeOrder(String tenantId, String key, String paymentId, String holdId, String journalId);

    Order rejectOrder(String tenantId, String key, String paymentId, String reasonCode, String reasonMessage);
}
