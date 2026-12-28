package com.horus.bap.payments.domain.model.ops;

import java.util.Set;

/**
 * The signed-in person behind an operator call: the token subject, the name shown to colleagues and the payments-ops roles the token
 * carries. Built from the authenticated token only, never from a request body.
 */
public record OpsActor(String id, String name, Set<OpsRole> roles) {

    public OpsActor {
        if (id == null || id.isBlank()) {
            throw new IllegalArgumentException("an operator needs an id");
        }
        name = name == null || name.isBlank() ? id : name;
        roles = Set.copyOf(roles);
    }

    /** The id the audit trail shows for work the service starts itself, such as the daily match (#734). */
    public static final String SYSTEM_DAILY_MATCH = "system:daily-match";

    /** The system as the starter of a run: no roles, and the audit trail names it as SYSTEM. */
    public static OpsActor dailyMatch() {
        return new OpsActor(SYSTEM_DAILY_MATCH, "System (daily match)", Set.of());
    }

    public boolean has(OpsRole role) {
        return roles.contains(role);
    }

    /** The highest role the person holds, for the audit trail; NONE for a signed-in operator without one. */
    public String roleName() {
        return SYSTEM_DAILY_MATCH.equals(id) ? "SYSTEM" : has(OpsRole.CHECKER) ? "CHECKER" : has(OpsRole.MAKER) ? "MAKER" : has(OpsRole.VIEWER) ? "VIEWER" : "NONE";
    }
}
