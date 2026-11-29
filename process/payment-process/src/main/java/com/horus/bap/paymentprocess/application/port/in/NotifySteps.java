package com.horus.bap.paymentprocess.application.port.in;

import com.horus.bap.commons.money.Money;
import com.horus.bap.paymentprocess.domain.model.SubprocessResult;

/** Application steps supporting {@code pay-notify-v1}. */
public interface NotifySteps {

    String sendAlert(String tenantId, String key, String partyId, String channel, String event,
                     String template, String message, Money amount, String payeeNameMasked, String reference);

    SubprocessResult buildResult(String tenantId, boolean sent, String decisionId,
                                 String alertId, String channel, String template);
}
