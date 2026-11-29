package com.horus.bap.payments.domain.model;

/** Lifecycle state of a limit counter reservation (W22, W55). */
public enum ReservationStatus {
    RESERVED,
    RELEASED,
    EXPIRED,
    CONSUMED
}
