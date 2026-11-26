package com.horus.bap.paymentprocess.application.port.out;

import com.horus.bap.paymentprocess.domain.model.PaymentCase;
import java.util.Optional;

public interface CaseStore {

    void insert(PaymentCase paymentCase);

    Optional<PaymentCase> find(String tenantId, String paymentId);

    /** Writes the status, reason, limit decision, hold, journal and completion time of the case. */
    void update(PaymentCase paymentCase);

    void setInstanceId(String tenantId, String paymentId, String instanceId);
}
