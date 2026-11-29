package com.horus.bap.payments.application.port.in;

import com.horus.bap.payments.domain.model.Biller;
import com.horus.bap.payments.domain.model.BillerStatus;
import java.util.List;

/** Query registered billers and their settlement mode (W14). */
public interface BillerUseCase {

    List<Biller> list(String tenantId, BillerStatus status);

    Biller get(String tenantId, String billerCode);
}
