package com.horus.bap.payments.application.port.out;

import com.horus.bap.payments.domain.model.FastParticipant;
import java.util.List;
import java.util.Optional;

public interface FastParticipantStore {

    List<FastParticipant> list(Boolean active);

    Optional<FastParticipant> findByBankCode(String bankCode);
}
