package com.horus.bap.customer.screening;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import com.horus.bap.customer.application.service.screening.ScreeningPolicy;
import com.horus.bap.customer.domain.screening.Action;
import com.horus.bap.customer.domain.screening.ControlChange;
import com.horus.bap.customer.domain.screening.Hold;
import com.horus.bap.customer.domain.screening.HoldKind;
import com.horus.bap.customer.domain.screening.HitClass;
import com.horus.bap.customer.domain.screening.Projection;
import com.horus.bap.customer.domain.screening.RolesMode;
import java.time.Instant;
import java.util.List;
import java.util.Set;
import org.junit.jupiter.api.Test;

/** ADR-0012 decisions 4, 5, 8 and 9: the projection of holds and the floors of a bank profile. */
class ScreeningDomainTest {

    static Hold hold(HoldKind k, String source) {
        return new Hold("h-" + k + source, "C-1001", k, "CASE", source);
    }

    @Test
    void noHoldLeavesTheLifecycleStatusAndNoRestriction() {
        assertThat(Projection.of("ACTIVE", List.of())).isEqualTo(new Projection(false, "ACTIVE"));
    }

    @Test
    void interimAndRestrictHoldsRestrictWithoutSuspending() {
        assertThat(Projection.of("ACTIVE", List.of(hold(HoldKind.INTERIM, "cas1")))).isEqualTo(new Projection(true, "ACTIVE"));
        assertThat(Projection.of("ACTIVE", List.of(hold(HoldKind.RESTRICT, "cas1"), hold(HoldKind.RESTRICT, "cas2"))))
                .isEqualTo(new Projection(true, "ACTIVE"));
    }

    @Test
    void aSuspendHoldSuspendsAndKeepsRestrictedFalseUnlessAnotherHoldRestricts() {
        assertThat(Projection.of("ACTIVE", List.of(hold(HoldKind.SUSPEND, "fraud1")))).isEqualTo(new Projection(false, "SUSPENDED"));
        assertThat(Projection.of("ACTIVE", List.of(hold(HoldKind.SUSPEND, "f"), hold(HoldKind.RESTRICT, "c")))).isEqualTo(new Projection(true, "SUSPENDED"));
    }

    @Test
    void aProposalSealCoversTenantPartyMakerActionReasonCaseAndVersion() {
        java.util.function.UnaryOperator<String> seal = text -> Integer.toHexString(text.hashCode());
        var c = ControlChange.propose("bank-a", "chg1", "cas1", 4, "C-1001", Action.RESTRICT, "Name and date of birth match", "maker", Instant.EPOCH, seal);
        assertThat(c.intact(seal)).isTrue();
        String base = ControlChange.canonical("bank-a", "cas1", 4, "C-1001", Action.RESTRICT, "Name and date of birth match", "maker");
        assertThat(ControlChange.canonical("bank-a", "cas1", 5, "C-1001", Action.RESTRICT, "Name and date of birth match", "maker")).isNotEqualTo(base);
        assertThat(ControlChange.canonical("bank-a", "cas1", 4, "C-1001", Action.DISMISS, "Name and date of birth match", "maker")).isNotEqualTo(base);
        assertThat(ControlChange.canonical("bank-a", "cas1", 4, "C-1002", Action.RESTRICT, "Name and date of birth match", "maker")).isNotEqualTo(base);
        assertThat(ControlChange.canonical("bank-a", "cas1", 4, "C-1001", Action.RESTRICT, "Name and date of birth match", "other")).isNotEqualTo(base);
        assertThat(ControlChange.canonical("bank-b", "cas1", 4, "C-1001", Action.RESTRICT, "Name and date of birth match", "maker")).isNotEqualTo(base);
    }

    static ScreeningPolicy policy(boolean bank, RolesMode mode, Set<Action> actions, HitClass interim) {
        return new ScreeningPolicy(bank, mode, "compliance-operator", "compliance-analyst", "compliance-approver", actions, interim);
    }

    @Test
    void aBankProfileRefusesSingleRolesMode() {
        assertThatThrownBy(() -> policy(true, RolesMode.SINGLE, Set.of(Action.RESTRICT), HitClass.TRUE_HIT).validate())
                .hasMessageContaining("SINGLE");
        policy(true, RolesMode.SPLIT, Set.of(Action.RESTRICT), HitClass.TRUE_HIT).validate();
    }

    @Test
    void aBankProfileRefusesTheInterimHoldOffAndNoEnabledAction() {
        assertThatThrownBy(() -> policy(true, RolesMode.SPLIT, Set.of(Action.RESTRICT), null).validate()).hasMessageContaining("interim");
        assertThatThrownBy(() -> policy(true, RolesMode.SPLIT, Set.of(), HitClass.TRUE_HIT).validate()).hasMessageContaining("RESTRICT");
    }

    @Test
    void theDemoProfileMayRelaxTheFloors() {
        policy(false, RolesMode.SINGLE, Set.of(Action.RESTRICT, Action.SUSPEND), HitClass.TRUE_HIT).validate();
        policy(false, RolesMode.SINGLE, Set.of(), null).validate();
    }

    @Test
    void splitModeNeedsTwoDifferentRoles() {
        var same = new ScreeningPolicy(false, RolesMode.SPLIT, "op", "x", "x", Set.of(Action.RESTRICT), HitClass.TRUE_HIT);
        assertThatThrownBy(same::validate).hasMessageContaining("SPLIT");
    }
}
