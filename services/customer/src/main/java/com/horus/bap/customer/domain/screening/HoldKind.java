package com.horus.bap.customer.domain.screening;

/** What a hold does to the party. RESTRICT and INTERIM set {@code restricted}; SUSPEND sets status SUSPENDED. */
public enum HoldKind { RESTRICT, SUSPEND, INTERIM }
