package com.horus.bap.payments.application.port.out;

import com.horus.bap.payments.domain.model.Biller;
import com.horus.bap.payments.domain.model.BillerStatus;
import java.util.List;
import java.util.Optional;

public interface BillerStore {

    List<Biller> list(String tenantId, BillerStatus status);

    Optional<Biller> findByCode(String tenantId, String billerCode);
}
