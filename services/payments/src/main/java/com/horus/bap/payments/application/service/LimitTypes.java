package com.horus.bap.payments.application.service;

import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import java.util.TreeSet;

/**
 * One limit type per kind of payment (#641). A payment type can be known by another name than the limit it counts under: the app and the
 * back office say {@code SG_BILL}, the limit rules and the customer's own limits say {@code BILL_PAYMENT}. Counters, bank caps and own
 * limits meet under the one canonical name; what an earlier release stored under another name is still found through {@link #names}.
 * Every path that takes a type from a caller goes through {@link #canonical} (or {@link #requireKnown}) first, and nothing trims it later.
 */
public final class LimitTypes {

    private final Set<String> known;
    private final Map<String, String> canonicalByAlias;

    /**
     * @param known the limit types payments count under, the {@code limitType} values of the limit rule set
     * @param canonicalByAlias each other name and the limit type it stands for, which must be a known one
     */
    public LimitTypes(Set<String> known, Map<String, String> canonicalByAlias) {
        this.known = Set.copyOf(known);
        Map<String, String> map = new LinkedHashMap<>();
        canonicalByAlias.forEach((alias, type) -> {
            if (type == null || !known.contains(type) || known.contains(alias)) {
                throw new IllegalArgumentException("limit type alias " + alias + " must be another name of one of " + new TreeSet<>(known) + ", not of " + type);
            }
            map.put(alias, type);
        });
        this.canonicalByAlias = Map.copyOf(map);
    }

    /** @return the limit type this name counts under, without spaces around it; a name with no alias is its own limit type */
    public String canonical(String type) {
        if (type == null) {
            return null;
        }
        String name = type.trim();
        return canonicalByAlias.getOrDefault(name, name);
    }

    /** @return the limit type a payment type is another name of; empty when the rule set alone decides where it counts */
    public Optional<String> aliasOf(String paymentType) {
        return Optional.ofNullable(canonicalByAlias.get(paymentType));
    }

    /**
     * @return the limit type this name counts under
     * @throws IllegalArgumentException when no payment counts under it, so a typo never becomes a cap that matches nothing
     */
    public String requireKnown(String type) {
        String canonical = canonical(type);
        if (canonical == null || !known.contains(canonical)) {
            throw new IllegalArgumentException("limitType must be one of " + new TreeSet<>(known));
        }
        return canonical;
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
