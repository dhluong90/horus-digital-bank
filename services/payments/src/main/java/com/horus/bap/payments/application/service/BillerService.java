package com.horus.bap.payments.application.service;

import com.horus.bap.payments.application.port.in.BillerUseCase;
import com.horus.bap.payments.application.port.out.BillerStore;
import com.horus.bap.payments.domain.model.Biller;
import com.horus.bap.payments.domain.model.BillerStatus;
import java.util.List;

/** Reads tenant biller configurations and settlement modes (W14). */
public class BillerService implements BillerUseCase {

    private final BillerStore store;

    public BillerService(BillerStore store) {
        this.store = store;
    }

    @Override
    public List<Biller> list(String tenantId, BillerStatus status) {
        return store.list(tenantId, status);
    }

    @Override
    public Biller get(String tenantId, String billerCode) {
        return store.findByCode(tenantId, billerCode)
            .orElseThrow(() -> new BillerNotFound(billerCode));
    }
}
