package com.horus.bap.payments.application.port.out;

import com.horus.bap.payments.domain.model.CustomerLimit;
import com.horus.bap.payments.domain.model.CustomerLimitAudit;
import java.time.Instant;
import java.util.List;
import java.util.Optional;

/** Customer limits (#300). Every read and write is for one tenant; a raise is due by the database clock. */
public interface CustomerLimitStore {

    Optional<CustomerLimit> find(String tenantId, String partyId, String limitType);

    Optional<CustomerLimit> findForUpdate(String tenantId, String partyId, String limitType);

    List<CustomerLimit> list(String tenantId, String partyId);

    /** @return false when the customer already has a row for this type */
    boolean insert(CustomerLimit limit, Instant now);

    /** Writes the limit in force and the pending raise, and bumps the version; false when the version moved. */
    boolean update(CustomerLimit next, Instant now);

    /** Records that an iam step-up was used for this change; false when it was used before, for anything. */
    boolean useStepUp(String tenantId, String authorisationRef, String changeKey, Instant at);

    void audit(CustomerLimitAudit audit);

    /** Raises whose wait has elapsed, under a row lock that skips rows another replica holds. Run inside a transaction. */
    List<CustomerLimit> claimDueForUpdate(int limit);
}
