package com.horus.bap.customer.application.port.out;

import com.horus.bap.customer.domain.model.Party;
import java.util.Optional;

public interface CustomerStore {

    Optional<Party> party(String tenantId, String partyId);
}
