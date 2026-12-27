package com.horus.bap.payments.application.service;

import com.horus.bap.payments.application.port.in.BlockCustomerUseCase;
import com.horus.bap.payments.application.port.out.CustomerDirectory;
import com.horus.bap.payments.application.port.out.CustomerLookupAudit;
import com.horus.bap.payments.domain.model.CustomerLookup;
import com.horus.bap.payments.domain.model.CustomerLookup.Outcome;
import com.horus.bap.payments.domain.model.HolderNameMask;
import java.time.Clock;
import java.util.Optional;
import java.util.function.Supplier;

/** The customer lookup of the block form (#666). The full name stays in this method: it is masked at once and never stored or logged. */
public class BlockCustomerService implements BlockCustomerUseCase {

    private final CustomerDirectory customers;
    private final CustomerLookupAudit audit;
    private final Clock clock;
    private final Supplier<String> ids;

    public BlockCustomerService(CustomerDirectory customers, CustomerLookupAudit audit, Clock clock, Supplier<String> ids) {
        this.customers = customers;
        this.audit = audit;
        this.clock = clock;
        this.ids = ids;
    }

    @Override
    public CustomerLookup lookUp(String tenantId, String partyId, String actor) {
        CustomerLookup answer = ask(tenantId, partyId);
        audit.record(tenantId, "aud_" + ids.get(), partyId, actor, answer.outcome(), clock.instant());
        return answer;
    }

    private CustomerLookup ask(String tenantId, String partyId) {
        try {
            Optional<String> name = customers.findHolderName(tenantId, partyId);
            return name.map(n -> new CustomerLookup(Outcome.FOUND, HolderNameMask.mask(n)))
                .orElseGet(() -> new CustomerLookup(Outcome.NOT_FOUND, null));
        } catch (CustomerDirectory.Unavailable e) {
            return new CustomerLookup(Outcome.UNAVAILABLE, null);
        }
    }
}
