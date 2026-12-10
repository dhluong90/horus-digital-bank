package com.horus.bap.paymentsbff.application.port.out;

import com.horus.bap.paymentsbff.domain.model.Payee;
import java.util.List;
import java.util.Optional;

/** The customer service: the saved payees of one party. Called with this service's token and the customer named in a verified header (#48). */
public interface PayeeDirectory {

    List<Payee> list(String tenantId, String partyId);

    Optional<Payee> find(String tenantId, String partyId, String payeeId);
}
