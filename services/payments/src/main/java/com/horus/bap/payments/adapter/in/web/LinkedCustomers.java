package com.horus.bap.payments.adapter.in.web;

import com.horus.bap.payments.config.M4Properties;
import java.util.Collection;
import java.util.LinkedHashSet;
import java.util.Set;
import org.springframework.security.core.context.SecurityContextHolder;
import org.springframework.security.oauth2.server.resource.authentication.JwtAuthenticationToken;

/** The customer numbers the signed-in operator holds as a customer, from the token's linked-customer claim. */
final class LinkedCustomers {

    private LinkedCustomers() {
    }

    /** Empty for an operator who is no customer; {@code null} when the token does not say, and then the caller must refuse. */
    static Set<String> of(M4Properties.Recall props) {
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
