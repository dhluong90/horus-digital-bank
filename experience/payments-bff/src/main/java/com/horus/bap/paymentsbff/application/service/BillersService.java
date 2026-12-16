package com.horus.bap.paymentsbff.application.service;

import com.horus.bap.paymentsbff.application.port.in.BillersUseCase;
import com.horus.bap.paymentsbff.application.port.out.PaymentsGateway;
import com.horus.bap.paymentsbff.domain.model.Biller;
import com.horus.bap.paymentsbff.domain.model.BillerFigures;
import java.util.List;
import java.util.Optional;

/** Billers for the app. The customer is always the caller; the reference goes to payments in the body and is never logged. */
public class BillersService implements BillersUseCase {

    private final PaymentsGateway payments;

    public BillersService(PaymentsGateway payments) {
        this.payments = payments;
    }

    @Override
    public List<Biller> list(String tenantId, String customerId) {
        return payments.listBillers(tenantId, customerId);
    }

    @Override
    public void checkReference(String tenantId, String customerId, String billerCode, String reference) {
        payments.checkBillReference(tenantId, customerId, billerCode, reference);
    }

    @Override
    public Optional<BillerFigures> figures(String tenantId, String customerId, String billerCode, String reference) {
        return payments.readBillerFigures(tenantId, customerId, billerCode, reference);
    }
}
