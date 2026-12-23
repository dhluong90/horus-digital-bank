package com.horus.bap.payments.domain.model.ops;

/** The three roles of a person on payments operations (D-124, D-128). A person may hold more than one; the API checks each action against the role it needs. */
public enum OpsRole {
    MAKER, CHECKER, VIEWER
}
