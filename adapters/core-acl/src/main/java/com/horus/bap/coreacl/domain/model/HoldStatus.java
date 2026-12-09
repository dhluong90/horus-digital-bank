package com.horus.bap.coreacl.domain.model;

/** The core's state of a channel hold. Only an ACTIVE hold earmarks available balance. */
public enum HoldStatus {
    ACTIVE, CONSUMED, RELEASED, EXPIRED
}
