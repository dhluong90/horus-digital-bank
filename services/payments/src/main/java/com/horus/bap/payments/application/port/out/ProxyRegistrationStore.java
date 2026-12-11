package com.horus.bap.payments.application.port.out;

import com.horus.bap.payments.domain.model.ProxyRegistration;
import java.time.Instant;
import java.util.List;
import java.util.Optional;

/** Registrations kept in this service's database. Every read is by tenant and party; another party's id is "not found". */
public interface ProxyRegistrationStore {

    /** Stores a new ACTIVE registration; the reference of the step-up that approved it must not have been used before. */
    boolean insert(ProxyRegistration registration, Instant usedAt);

    /** The party's own registration, active or removed; empty for any other party's id. */
    Optional<ProxyRegistration> find(String tenantId, String partyId, String registrationId);

    /** Active registrations of the party, oldest first. */
    List<ProxyRegistration> active(String tenantId, String partyId);

    /** @return false when it was not active */
    boolean markRemoved(String tenantId, String partyId, String registrationId, Instant at);
}
