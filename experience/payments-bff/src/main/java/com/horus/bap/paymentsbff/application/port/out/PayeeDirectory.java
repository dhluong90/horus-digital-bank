package com.horus.bap.paymentsbff.application.port.out;

import com.horus.bap.paymentsbff.domain.model.Payee;
import java.util.List;
import java.util.Optional;

/** The customer service: the saved payees of one party. Called with this service's token and the customer named in a verified header (#48). */
public interface PayeeDirectory {

    List<Payee> list(String tenantId, String partyId);

    Optional<Payee> find(String tenantId, String partyId, String payeeId);

    /** The destination of a new payee: an account (with a bank code for another bank) or a proxy. */
    record NewPayee(String name, String accountId, String bankCode, String proxyType, String proxyValue) {
    }

    /**
     * The three changes below spend a one-time step-up inside {@code customer}, which owns the payee. The token is passed on in the
     * {@code X-Step-Up-Token} header for this one call and is not kept. A payee of another customer answers as not found.
     */
    Payee add(String tenantId, String partyId, String idempotencyKey, String stepUpToken, NewPayee payee);

    Payee rename(String tenantId, String partyId, String idempotencyKey, String stepUpToken, String payeeId, String name);

    Payee delete(String tenantId, String partyId, String idempotencyKey, String stepUpToken, String payeeId);
}
