package com.horus.bap.payments.adapter.in.web;

import com.horus.bap.payments.config.M4Properties;
import java.util.Collection;
import java.util.LinkedHashSet;
import java.util.Set;
import org.springframework.security.core.context.SecurityContextHolder;
import org.springframework.security.oauth2.server.resource.authentication.JwtAuthenticationToken;

/**
 * The customer identities the signed-in operator also holds, from the token's linked-customer claim. Empty when the claim says the operator
 * is no customer; {@code null} when the token has no such claim, and the caller must then refuse, because it cannot tell.
 */
final class LinkedCustomers {

    private LinkedCustomers() {
    }

    static Set<String> ofCaller(M4Properties.Recall props) {
        Object claim = SecurityContextHolder.getContext().getAuthentication() instanceof JwtAuthenticationToken t
                ? t.getToken().getClaim(props.linkedCustomerClaim()) : null;
        Set<String> linked = new LinkedHashSet<>();
        if (claim instanceof Collection<?> values) {
            values.forEach(v -> linked.add(String.valueOf(v).strip()));
        } else if (claim != null) {
            linked.add(String.valueOf(claim).strip());
        }
        linked.removeIf(String::isEmpty);
        if (linked.isEmpty()) {
            return null;
        }
        linked.remove(props.noLinkMarker()); // the marker alone leaves an empty set: the operator is no customer
        return Set.copyOf(linked);
    }
}
