package com.horus.bap.paymentsbff.application.port.in;

import com.horus.bap.paymentsbff.domain.model.Payee;
import java.util.List;
import java.util.Optional;

public interface PayeesUseCase {

    List<Payee> list(String tenantId, String customerId);

    /** Empty when the payee does not exist or belongs to someone else. */
    Optional<Payee> find(String tenantId, String customerId, String payeeId);
}
