package com.horus.bap.customer.application.service.screening;

import com.horus.bap.customer.domain.screening.Action;
import com.horus.bap.customer.domain.screening.HitClass;
import com.horus.bap.customer.domain.screening.RolesMode;
import java.util.EnumSet;
import java.util.Set;

/**
 * The profile values this slice reads (ADR-0012 decisions 5, 8 and 9). Built from configuration, never from a request.
 *
 * @param bankProfile       true in a bank profile, which turns the floors below on
 * @param rolesMode         SINGLE or SPLIT for DISMISS and LIFT
 * @param operatorRole      the role that proposes and approves RESTRICT and SUSPEND (and DISMISS and LIFT in SINGLE)
 * @param analystRole       the role that proposes DISMISS and LIFT in SPLIT
 * @param approverRole      the role that approves DISMISS and LIFT in SPLIT
 * @param enabledActions    which of RESTRICT and SUSPEND the bank enables; DISMISS and LIFT are always available
 * @param interimMinClass   the weakest class that places the interim hold; null means the interim hold is off
 */
public record ScreeningPolicy(boolean bankProfile, RolesMode rolesMode, String operatorRole, String analystRole, String approverRole,
                              Set<Action> enabledActions, HitClass interimMinClass) {

    public ScreeningPolicy {
        enabledActions = Set.copyOf(enabledActions.isEmpty() ? EnumSet.noneOf(Action.class) : EnumSet.copyOf(enabledActions));
    }

    /**
     * The floors of a bank profile, checked at startup: SPLIT roles, the interim hold on for a TRUE_HIT, and at least one of RESTRICT
     * and SUSPEND enabled. A demo profile may relax all three.
     */
    public void validate() {
        if (operatorRole == null || operatorRole.isBlank()) {
            throw new IllegalStateException("customer.rescreen.roles.operator must not be blank");
        }
        if (rolesMode == RolesMode.SPLIT && (isBlank(analystRole) || isBlank(approverRole) || analystRole.equals(approverRole))) {
            throw new IllegalStateException("customer.rescreen.roles.mode=SPLIT needs two different analyst and approver roles");
        }
        if (!bankProfile) {
            return;
        }
        if (rolesMode == RolesMode.SINGLE) {
            throw new IllegalStateException("a bank profile refuses customer.rescreen.roles.mode=SINGLE (floor: SPLIT)");
        }
        if (interimMinClass == null) {
            throw new IllegalStateException("a bank profile refuses an interim hold that is off for TRUE_HIT");
        }
        if (!enabledActions.contains(Action.RESTRICT) && !enabledActions.contains(Action.SUSPEND)) {
            throw new IllegalStateException("a bank profile cannot enable neither RESTRICT nor SUSPEND");
        }
    }

    boolean enabled(Action a) {
        return a.releasesControl() || enabledActions.contains(a);
    }

    boolean placesInterimHold(HitClass c) {
        return interimMinClass != null && c.atLeast(interimMinClass);
    }

    String makerRole(Action a) {
        return a.releasesControl() && rolesMode == RolesMode.SPLIT ? analystRole : operatorRole;
    }

    String checkerRole(Action a) {
        return a.releasesControl() && rolesMode == RolesMode.SPLIT ? approverRole : operatorRole;
    }

    private static boolean isBlank(String s) {
        return s == null || s.isBlank();
    }
}
