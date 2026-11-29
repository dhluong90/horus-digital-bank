package com.horus.bap.payments.application.port.in;

import com.horus.bap.payments.domain.model.FastParticipant;
import java.util.List;

/** Query Singapore FAST participant directory and account formats (W13). */
public interface FastParticipantUseCase {

    List<FastParticipant> list(Boolean active);

    FastParticipant get(String bankCode);
}
