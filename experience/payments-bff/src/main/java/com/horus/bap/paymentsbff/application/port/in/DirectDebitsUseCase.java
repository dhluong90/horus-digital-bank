package com.horus.bap.paymentsbff.application.port.in;

import com.horus.bap.paymentsbff.application.port.out.DirectDebitsGateway.Done;
import com.horus.bap.paymentsbff.domain.model.DirectDebit;
import com.horus.bap.paymentsbff.domain.model.DirectDebit.Amount;
import java.util.List;

/** The signed-in customer sees and answers their own GIRO direct debits (#313, #314). */
public interface DirectDebitsUseCase {

    List<DirectDebit> list(String tenantId, String customerId);

    DirectDebit get(String tenantId, String customerId, String mandateId);

    Done approve(String tenantId, String customerId, String idempotencyKey, String mandateId, Amount limit, String stepUpToken);

    Done reject(String tenantId, String customerId, String idempotencyKey, String mandateId);

    Done setLimit(String tenantId, String customerId, String idempotencyKey, String mandateId, Amount limit, String stepUpToken);

    Done cancel(String tenantId, String customerId, String idempotencyKey, String mandateId, String stepUpToken);
}
