package com.horus.bap.customer.domain.screening;

/** How strong a match is. Ordered: a later constant is the higher risk. */
public enum HitClass {
    POSSIBLE_HIT, TRUE_HIT;

    public boolean atLeast(HitClass other) {
        return compareTo(other) >= 0;
    }
}
