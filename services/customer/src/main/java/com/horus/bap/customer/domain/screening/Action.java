package com.horus.bap.customer.domain.screening;

/** What an operator proposes for a case. */
public enum Action {
    RESTRICT, SUSPEND, DISMISS, LIFT;

    /** RESTRICT, SUSPEND and DISMISS are decided on an open case; LIFT on a case that owns a final hold. */
    public CaseStatus requiredCaseStatus() {
        return this == LIFT ? CaseStatus.RESTRICTED : CaseStatus.OPEN;
    }

    public CaseStatus proposedStatus() {
        return this == LIFT ? CaseStatus.LIFT_PROPOSED : CaseStatus.PROPOSED;
    }

    /** Where the case goes when the checker approves. */
    public CaseStatus approvedStatus() {
        return switch (this) {
            case RESTRICT, SUSPEND -> CaseStatus.RESTRICTED;
            case DISMISS -> CaseStatus.DISMISSED;
            case LIFT -> CaseStatus.CLOSED;
        };
    }

    /** Where the case goes when the checker rejects: back to the state before the proposal. */
    public CaseStatus rejectedStatus() {
        return requiredCaseStatus();
    }

    /** DISMISS and LIFT may need two different roles (rescreen.roles.mode); RESTRICT and SUSPEND never do. */
    public boolean releasesControl() {
        return this == DISMISS || this == LIFT;
    }

    public HoldKind finalHold() {
        return switch (this) {
            case RESTRICT -> HoldKind.RESTRICT;
            case SUSPEND -> HoldKind.SUSPEND;
            default -> throw new IllegalStateException(this + " places no hold");
        };
    }
}
