package com.horus.bap.paymentsbff.application.port.in;

import com.horus.bap.paymentsbff.domain.model.Biller;
import com.horus.bap.paymentsbff.domain.model.BillerFigures;
import java.util.List;
import java.util.Optional;

/** The billers the customer can pay, a reference check and, for the bank's own card or loan, the figures the processor returns. */
public interface BillersUseCase {

    List<Biller> list(String tenantId, String customerId);

    /** Refused with 422 BILLER_REFERENCE_INVALID, the same words for a wrong format and a wrong check digit. */
    void checkReference(String tenantId, String customerId, String billerCode, String reference);

    /** Empty when the processor returned nothing for this customer: no figures are shown and the payment is still allowed. */
    Optional<BillerFigures> figures(String tenantId, String customerId, String billerCode, String reference);
}
