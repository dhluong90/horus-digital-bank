package com.horus.bap.payments.adapter.in.web;

/** The authorisation expressions of the operations API: the scope of the token and the role of the person, both (D-124, D-128). */
final class OpsAuth {

    static final String READ = "hasAuthority('SCOPE_svc:payments.ops.read') and @opsAccess.reader(authentication)";
    /** Repair cases and money cases: the read scope, and a maker or a checker. A viewer follows a payment through its trace (D-158). */
    static final String CASE_READ = "hasAuthority('SCOPE_svc:payments.ops.read') and @opsAccess.makerOrChecker(authentication)";
    static final String MAKE = "hasAuthority('SCOPE_svc:payments.ops.make') and @opsAccess.maker(authentication)";
    static final String CHECK = "hasAuthority('SCOPE_svc:payments.ops.check') and @opsAccess.checker(authentication)";
    static final String MAKE_OR_CHECK = "(hasAuthority('SCOPE_svc:payments.ops.make') or hasAuthority('SCOPE_svc:payments.ops.check'))"
            + " and @opsAccess.makerOrChecker(authentication)";
    /**
     * Added to the scope of a route that decides a limit, a switch or a block: only a checker decides (D-150). The services refuse the
     * person who asked, whatever their role.
     */
    static final String BY_CHECKER = " and @opsAccess.checker(authentication)";
    /** Added to the scope of a read that a viewer's work does not need: call-back holds, switches and the audit of controls (D-158). */
    static final String BY_MAKER_OR_CHECKER = " and @opsAccess.makerOrChecker(authentication)";
    /**
     * The commands on a payment held for a check (D-149): the scope and a signed-in operator. The maker or checker role is checked by the
     * service, which records the refusal, so every command must call the service's role check first.
     */
    static final String HELD_COMMAND = "hasAuthority('SCOPE_svc:payments.held-decisions') and @opsAccess.signedIn(authentication)";
    /** Reading those decisions: the scope, then the maker or checker role. A viewer has neither. */
    static final String HELD_READ = "hasAuthority('SCOPE_svc:payments.held-decisions') and @opsAccess.makerOrChecker(authentication)";
    /** The process that drives payments: the service scope alone, never an on-behalf token. */
    /** Rule decisions reported by the payment process (#332): a narrow trace-write scope, held by payment-process-svc only, no ops or order scope. */
    static final String TRACE_WRITE = "hasAuthority('SCOPE_svc:payments.trace-write')";
    static final String PROCESS_WRITE = "hasAuthority('SCOPE_svc:payments.write') and !hasAuthority('SCOPE_svc:on-behalf')";

    private OpsAuth() {
    }
}
