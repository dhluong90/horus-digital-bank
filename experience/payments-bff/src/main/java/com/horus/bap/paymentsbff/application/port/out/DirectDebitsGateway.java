package com.horus.bap.paymentsbff.application.port.out;

import com.horus.bap.paymentsbff.domain.model.DirectDebit;
import com.horus.bap.paymentsbff.domain.model.DirectDebit.Amount;
import java.util.List;

/** The payments service: GIRO direct debits. Called with this service's token and the customer named in a verified header. */
public interface DirectDebitsGateway {

    /** {@code replayed} is true when payments answered the first result of the same key again. */
    record Done(DirectDebit directDebit, boolean replayed) {
    }

    List<DirectDebit> list(String tenantId, String customerId);

    DirectDebit get(String tenantId, String customerId, String mandateId);

    Done approve(String tenantId, String customerId, String idempotencyKey, String mandateId, Amount limit, String stepUpToken);

    Done reject(String tenantId, String customerId, String idempotencyKey, String mandateId);

    /** {@code stepUpToken} is null when the limit is lowered. */
    Done setLimit(String tenantId, String customerId, String idempotencyKey, String mandateId, Amount limit, String stepUpToken);

    Done cancel(String tenantId, String customerId, String idempotencyKey, String mandateId, String stepUpToken);
}
