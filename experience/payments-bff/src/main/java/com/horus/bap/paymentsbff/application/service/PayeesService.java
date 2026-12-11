package com.horus.bap.paymentsbff.application.service;

import com.horus.bap.paymentsbff.application.port.in.PayeesUseCase;
import com.horus.bap.paymentsbff.application.port.out.PayeeDirectory;
import com.horus.bap.paymentsbff.domain.model.Payee;
import java.util.List;
import java.util.Optional;

/** Reads the caller's payees. A payee of another party is never returned, even when its id is guessed. */
public class PayeesService implements PayeesUseCase {

    private final PayeeDirectory directory;

    public PayeesService(PayeeDirectory directory) {
        this.directory = directory;
    }

    @Override
    public List<Payee> list(String tenantId, String customerId) {
        return directory.list(tenantId, customerId).stream().filter(p -> customerId.equals(p.partyId())).toList();
    }

    @Override
    public Optional<Payee> find(String tenantId, String customerId, String payeeId) {
        return directory.find(tenantId, customerId, payeeId).filter(p -> customerId.equals(p.partyId()));
    }
}
