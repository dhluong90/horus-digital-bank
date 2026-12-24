package com.horus.bap.payments.adapter.in.web;

/** The authorisation expressions of the operations API: the scope of the token and the role of the person, both (D-124, D-128). */
final class OpsAuth {

    static final String READ = "hasAuthority('SCOPE_svc:payments.ops.read') and @opsAccess.reader(authentication)";
    static final String MAKE = "hasAuthority('SCOPE_svc:payments.ops.make') and @opsAccess.maker(authentication)";
    static final String CHECK = "hasAuthority('SCOPE_svc:payments.ops.check') and @opsAccess.checker(authentication)";
    static final String MAKE_OR_CHECK = "(hasAuthority('SCOPE_svc:payments.ops.make') or hasAuthority('SCOPE_svc:payments.ops.check'))"
            + " and @opsAccess.makerOrChecker(authentication)";
    /** The decision on a payment held for a check: its own scope, then the role (D-149). A viewer has neither the scope nor a role that passes. */
    static final String HELD_MAKE = "hasAuthority('SCOPE_svc:payments.held-decisions') and @opsAccess.maker(authentication)";
    static final String HELD_CHECK = "hasAuthority('SCOPE_svc:payments.held-decisions') and @opsAccess.checker(authentication)";
    static final String HELD_READ = "hasAuthority('SCOPE_svc:payments.held-decisions') and @opsAccess.makerOrChecker(authentication)";
    /** The process that drives payments: the service scope alone, never an on-behalf token. */
    /** Rule decisions reported by the payment process (#332): a narrow trace-write scope, held by payment-process-svc only, no ops or order scope. */
    static final String TRACE_WRITE = "hasAuthority('SCOPE_svc:payments.trace-write')";
    static final String PROCESS_WRITE = "hasAuthority('SCOPE_svc:payments.write') and !hasAuthority('SCOPE_svc:on-behalf')";

    private OpsAuth() {
    }
}
