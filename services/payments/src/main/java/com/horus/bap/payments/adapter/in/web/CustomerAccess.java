package com.horus.bap.payments.adapter.in.web;

import com.horus.bap.commons.web.Caller;
import com.horus.bap.commons.web.ProblemException;
import java.util.Set;
import org.springframework.security.core.Authentication;
import org.springframework.security.core.context.SecurityContextHolder;

/**
 * Which customer-facing endpoints a channel BFF may call, and how ownership is kept (#317, same pattern as overseas in #530). A BFF holds
 * only {@code svc:payments.customer.read} and {@code svc:payments.customer.write}, never the broad process scopes. Such a caller is
 * "customer-scoped": the party an endpoint is asked about must be the customer in {@code X-Customer-Id}, or the call is refused. A caller
 * with a process scope (payment-process, operators) is not narrowed here; its own rules apply.
 */
final class CustomerAccess {

    static final String READ = "hasAnyAuthority('SCOPE_payments:read', 'SCOPE_svc:payments.read', 'SCOPE_svc:payments.customer.read')";
    static final String WRITE = "hasAnyAuthority('SCOPE_payments:write', 'SCOPE_svc:payments.write', 'SCOPE_svc:payments.customer.write')";

    private static final Set<String> PROCESS_SCOPES = Set.of("SCOPE_payments:read", "SCOPE_payments:write", "SCOPE_svc:payments.read",
            "SCOPE_svc:payments.write");

    private CustomerAccess() {
    }

    /** True when the caller holds only the customer-facing scopes, so it may act for the customer in its token or header and no other. */
    static boolean customerScoped() {
        Authentication auth = SecurityContextHolder.getContext().getAuthentication();
        return auth != null && auth.getAuthorities().stream().noneMatch(a -> PROCESS_SCOPES.contains(a.getAuthority()));
    }

    /** True only for a service that holds {@code svc:payments.read}; {@code payments:read} is also held by the customer apps. */
    static boolean serviceReader() {
        Authentication auth = SecurityContextHolder.getContext().getAuthentication();
        return auth != null && auth.getAuthorities().stream().anyMatch(a -> "SCOPE_svc:payments.read".equals(a.getAuthority()));
    }

    /** A customer-scoped caller may only ask about its own party; any other party is refused with 403. */
    static void requireOwnParty(String partyId) {
        if (customerScoped() && (partyId == null || !partyId.equals(Caller.current().requireCustomer()))) {
            throw new ProblemException(403, "PARTY_FORBIDDEN", "Forbidden", "The caller may only act for its own customer.");
        }
    }

    /** True when the order is visible to the caller: a process caller sees all, a customer-scoped one only its own party's. */
    static boolean mayRead(String ownerPartyId) {
        return !customerScoped() || ownerPartyId != null && ownerPartyId.equals(Caller.current().requireCustomer());
    }
}
