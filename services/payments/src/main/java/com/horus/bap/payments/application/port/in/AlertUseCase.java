package com.horus.bap.payments.application.port.in;

import com.horus.bap.payments.domain.model.PaymentAlert;
import java.util.List;

public interface AlertUseCase {

    record Page(List<PaymentAlert> data, String nextCursor) {
    }

    Page list(String tenantId, String partyId, String cursor, int limit);
}
