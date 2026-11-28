package com.horus.bap.customer.application.port.in;

import com.horus.bap.commons.money.Money;
import com.horus.bap.customer.domain.model.Alert;

public interface AlertUseCase {

    record SendAlert(String tenantId, String key, String partyId, String channel, String event, String template,
                     String message, Money amount, String payeeNameMasked, String reference, String correlationId) {
    }

    Alert send(SendAlert command);
}
