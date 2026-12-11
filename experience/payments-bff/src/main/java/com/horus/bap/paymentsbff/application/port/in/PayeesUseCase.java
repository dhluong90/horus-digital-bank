package com.horus.bap.paymentsbff.application.port.in;

import com.horus.bap.paymentsbff.application.port.out.PayeeDirectory;
import com.horus.bap.paymentsbff.domain.model.Payee;
import java.util.List;
import java.util.Optional;

public interface PayeesUseCase {

    List<Payee> list(String tenantId, String customerId);

    /** Empty when the payee does not exist or belongs to someone else. */
    Optional<Payee> find(String tenantId, String customerId, String payeeId);

    /** Saves a payee. A proxy payee gets a name check first. {@code stepUpToken} is relayed once and never kept. */
    Payee add(String tenantId, String customerId, String idempotencyKey, String stepUpToken, PayeeDirectory.NewPayee payee);

    Payee rename(String tenantId, String customerId, String idempotencyKey, String stepUpToken, String payeeId, String name);

    Payee delete(String tenantId, String customerId, String idempotencyKey, String stepUpToken, String payeeId);
}
