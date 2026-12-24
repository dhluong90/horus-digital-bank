package com.horus.bap.payments.application.service;

import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.Map;
import java.util.Set;

/**
 * One limit type per kind of payment (#641). A payment type can be known by another name than the limit it counts under: the app and the
 * back office say {@code SG_BILL}, the limit rules and the customer's own limits say {@code BILL_PAYMENT}. Counters, bank caps and own
 * limits meet under the one canonical name; what an earlier release stored under another name is still found through {@link #names}.
 */
public final class LimitTypes {

    private final Map<String, String> canonicalByAlias;

    /** @param canonicalByAlias each other name and the limit type it stands for; a limit type may not itself be another name */
    public LimitTypes(Map<String, String> canonicalByAlias) {
        Map<String, String> map = new LinkedHashMap<>();
        canonicalByAlias.forEach((alias, type) -> {
            if (type == null || type.isBlank() || canonicalByAlias.containsKey(type)) {
                throw new IllegalArgumentException("limit type alias " + alias + " must name a limit type that is not an alias itself, not " + type);
            }
            map.put(alias, type);
        });
        this.canonicalByAlias = Map.copyOf(map);
    }

    /** @return the limit type this name counts under; a name with no alias is its own limit type */
    public String canonical(String type) {
        return type == null ? null : canonicalByAlias.getOrDefault(type, type);
    }

    /** @return the limit type and every other name for it, the limit type first */
    public Set<String> names(String type) {
        String canonical = canonical(type);
        Set<String> names = new LinkedHashSet<>();
        names.add(canonical);
        canonicalByAlias.forEach((alias, target) -> {
            if (target.equals(canonical)) {
                names.add(alias);
            }
        });
        return names;
    }
}
