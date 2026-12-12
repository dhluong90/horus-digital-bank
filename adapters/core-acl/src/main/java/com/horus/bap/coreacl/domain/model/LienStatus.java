package com.horus.bap.coreacl.domain.model;

/** The core's state of a lien. Only an ACTIVE lien that has not expired locks funds. */
public enum LienStatus {
    ACTIVE, RELEASED, EXPIRED
}
