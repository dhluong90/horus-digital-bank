package com.horus.bap.paymenthubacl.domain.model;

/** The hub service level; the hub chooses the scheme (ADR-0008). */
public enum ServiceLevel {
    INSTANT, GIRO, HIGH_VALUE, XB_PAYNOW, SWIFT
}
