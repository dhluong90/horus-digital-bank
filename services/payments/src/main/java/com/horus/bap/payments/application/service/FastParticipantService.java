package com.horus.bap.payments.application.service;

import com.horus.bap.payments.application.port.in.FastParticipantUseCase;
import com.horus.bap.payments.application.port.out.FastParticipantStore;
import com.horus.bap.payments.domain.model.FastParticipant;
import java.util.List;

/** Reads Singapore FAST participant banks and their account number formats (W13). */
public class FastParticipantService implements FastParticipantUseCase {

    private final FastParticipantStore store;

    public FastParticipantService(FastParticipantStore store) {
        this.store = store;
    }

    @Override
    public List<FastParticipant> list(Boolean active) {
        return store.list(active);
    }

    @Override
    public FastParticipant get(String bankCode) {
        return store.findByBankCode(bankCode)
            .orElseThrow(() -> new FastParticipantNotFound(bankCode));
    }
}
