package com.horus.bap.payments.domain.model;

/** The answer to "whose number is this?" (#666). {@code nameMasked} is set only for {@link Outcome#FOUND}. */
public record CustomerLookup(Outcome outcome, String nameMasked) {

    public enum Outcome { FOUND, NOT_FOUND, UNAVAILABLE }
}
