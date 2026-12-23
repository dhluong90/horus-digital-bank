package com.horus.bap.payments.application.port.in;

import com.horus.bap.payments.domain.model.Biller;
import com.horus.bap.payments.domain.model.BillerFigures;
import com.horus.bap.payments.domain.model.BillerStatus;
import java.util.List;
import java.util.Optional;

/** Query registered billers and their settlement mode (W14). */
public interface BillerUseCase {

    List<Biller> list(String tenantId, BillerStatus status);

    Biller get(String tenantId, String billerCode);

    /**
     * Checks a customer's reference against the biller's format and check digit; it never asks the biller whether the account exists.
     * Throws 404 BILLER_NOT_FOUND or 422 BILLER_REFERENCE_INVALID.
     */
    void checkReference(String tenantId, String billerCode, String reference);

    /**
     * The card or loan figures the processor returns for a reference, shown only to the customer who owns it (D-114). Empty when the
     * processor returns nothing, the reference is not the customer's, or the biller has no figures (a utility). Counted against the
     * customer's read budget.
     */
    Optional<BillerFigures> figures(String tenantId, String customerId, String billerCode, String reference);
}
