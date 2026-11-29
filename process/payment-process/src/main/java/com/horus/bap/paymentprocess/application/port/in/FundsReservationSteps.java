package com.horus.bap.paymentprocess.application.port.in;

import com.horus.bap.commons.money.Money;
import com.horus.bap.paymentprocess.domain.model.SubprocessResult;

/** Application steps supporting {@code pay-funds-reservation-v1}. */
public interface FundsReservationSteps {

    SubprocessResult reserveFunds(String tenantId, String key, String paymentId, String debtorAccountId, Money amount);
}
