package com.horus.bap.payments.application.service;

import com.horus.bap.commons.web.ProblemException;
import com.horus.bap.payments.domain.model.PaymentBlock;
import com.horus.bap.payments.domain.model.TypeKillSwitch;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.TreeMap;
import java.util.TreeSet;

/**
 * Decides which payment type a kill switch or an operator block is for (#650). A payment type can have more than one name: an earlier back office saved
 * {@code SG_FAST} while the app sends {@code SG_FAST_ACCOUNT}. A switch is kept under the name orders are sent under, and a switch stored
 * under any other name of the type still stops its orders. A payment type with no other name is its own switch.
 * An operator block that names a payment type is read the same way.
 *
 * <p>These are not the names of {@link LimitTypes}: an own transfer has a limit of its own but is sent, and so stopped, as
 * {@code INTERNAL_TRANSFER}.
 */
public final class SwitchTypes {

    private static final Comparator<TypeKillSwitch> OFF_THEN_NEWEST =
        Comparator.comparing(TypeKillSwitch::switchOff).thenComparing(TypeKillSwitch::approvedAt);

    private final Map<String, String> sentAsByOtherName;
    private final Set<String> offered;

    /**
     * @param paymentTypes every payment type of the bank profile
     * @param sentAsByOtherName each other name of a type and the name its orders are sent under; a name mapped to itself is no other
     *     name, which is how a bank takes a packaged one away (an override cannot delete a key)
     * @param notSent payment types no order uses, so a switch on one would stop nothing
     */
    public SwitchTypes(Set<String> paymentTypes, Map<String, String> sentAsByOtherName, Set<String> notSent) {
        this.sentAsByOtherName = sentAsByOtherName.entrySet().stream().filter(e -> !e.getKey().equals(e.getValue()))
            .collect(java.util.stream.Collectors.toUnmodifiableMap(Map.Entry::getKey, Map.Entry::getValue));
        this.sentAsByOtherName.forEach((other, sentAs) -> {
            if (!paymentTypes.contains(other) || !paymentTypes.contains(sentAs) || this.sentAsByOtherName.containsKey(sentAs)
                    || notSent.contains(other) || notSent.contains(sentAs)) {
                throw new IllegalArgumentException("kill switch alias " + other + " must be another name of a payment type orders are sent under, not of " + sentAs);
            }
        });
        if (!paymentTypes.containsAll(notSent)) {
            throw new IllegalArgumentException("kill switch not-sent types must be payment types of the profile: " + new TreeSet<>(notSent));
        }
        Set<String> types = new TreeSet<>(paymentTypes);
        types.removeAll(this.sentAsByOtherName.keySet());
        types.removeAll(notSent);
        this.offered = java.util.Collections.unmodifiableSet(types);
    }

    /** @return the name the switch of this payment type is kept under, without spaces around it */
    public String canonical(String paymentType) {
        String name = paymentType.trim();
        return sentAsByOtherName.getOrDefault(name, name);
    }

    /** @return the payment types a switch can be set on, each once, by code */
    public Set<String> offered() {
        return offered;
    }

    /** @return true when orders of this payment type exist, so a switch on it stops something */
    public boolean canSwitch(String paymentType) {
        return paymentType != null && offered.contains(canonical(paymentType));
    }

    /** Refuses a payment type no order is sent under: a switch or a block on it would look in force and stop nothing. */
    public void requireSent(String paymentType) {
        if (!canSwitch(paymentType)) {
            throw ProblemException.unprocessable("PAYMENT_TYPE_UNKNOWN", "Unknown payment type",
                "No payment is sent as " + paymentType + ", so this would stop nothing.");
        }
    }

    /** @return the block under the name its orders are sent under; one without a payment type is for every type and stays so */
    public PaymentBlock named(PaymentBlock block) {
        return block.paymentType() == null ? block : block.named(canonical(block.paymentType()));
    }

    /** @return true when the block, stored under any name, covers this customer and payment type; no type asks about any type */
    public boolean covers(PaymentBlock block, String partyId, String paymentType) {
        return named(block).appliesTo(partyId, paymentType == null ? null : canonical(paymentType));
    }

    /** @return every name of the payment type: the one its switch is kept under first, then the others by code */
    public Set<String> names(String paymentType) {
        String canonical = canonical(paymentType);
        Set<String> names = new LinkedHashSet<>();
        names.add(canonical);
        sentAsByOtherName.entrySet().stream().filter(e -> e.getValue().equals(canonical)).map(Map.Entry::getKey).sorted().forEach(names::add);
        return names;
    }

    /** @return the state of each payment type once, under the name its switch is kept under; off wins when two names are stored */
    public List<TypeKillSwitch> inForce(List<TypeKillSwitch> stored) {
        Map<String, TypeKillSwitch> byType = new TreeMap<>();
        for (TypeKillSwitch s : stored) {
            byType.merge(canonical(s.paymentType()), s, (a, b) -> OFF_THEN_NEWEST.compare(a, b) >= 0 ? a : b);
        }
        List<TypeKillSwitch> states = new ArrayList<>();
        byType.forEach((type, s) -> states.add(s.named(type)));
        return List.copyOf(states);
    }

    /** @return true when a stored switch, under any name, stops orders of this payment type */
    public boolean stops(List<TypeKillSwitch> stored, String paymentType) {
        String canonical = canonical(paymentType);
        return stored.stream().anyMatch(s -> s.switchOff() && canonical(s.paymentType()).equals(canonical));
    }
}
