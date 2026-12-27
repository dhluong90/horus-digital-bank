package com.horus.bap.payments.domain.model.ops;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import java.time.Duration;
import java.time.Instant;
import java.util.Set;
import org.junit.jupiter.api.Test;

/** The lease and four-eyes rules of a repair case (D-124, D-125): an UNKNOWN SGD 250.00 order, Aisha prepares, Daniel decides. */
class RepairCaseTest {

    static final Instant T0 = Instant.parse("2026-12-15T09:00:00Z");
    static final Duration LEASE = Duration.ofMinutes(15);
    static final OpsActor AISHA = new OpsActor("aisha", "Aisha", Set.of(OpsRole.MAKER));
    static final OpsActor BEN = new OpsActor("ben", "Ben", Set.of(OpsRole.MAKER));
    static final OpsActor DANIEL = new OpsActor("daniel", "Daniel", Set.of(OpsRole.CHECKER));
    static final OpsActor ALSO_BOTH = new OpsActor("aisha", "Aisha", Set.of(OpsRole.MAKER, OpsRole.CHECKER));

    private static RepairCase opened() {
        return RepairCase.open("bank-a", "rpr_1", "pmt_1", "UNKNOWN_OUTCOME", "OUTCOME_UNKNOWN", null, "SGD", 25000, T0);
    }

    @Test
    void aLeaseIsHeldUntilItRunsOutThenAnotherMakerMayClaim() {
        RepairCase held = opened().claim(AISHA, T0, LEASE);
        assertThatThrownBy(() -> held.claim(BEN, T0.plus(Duration.ofMinutes(14)), LEASE))
                .isInstanceOfSatisfying(RepairRefused.class, e -> assertThat(e.code()).isEqualTo("REPAIR_CASE_HELD"));
        assertThat(held.claim(BEN, T0.plus(Duration.ofMinutes(16)), LEASE).claimedBy()).isEqualTo("ben");
    }

    @Test
    void aCheckerCannotClaim() {
        assertThatThrownBy(() -> opened().claim(DANIEL, T0, LEASE)).isInstanceOf(RepairRefused.class);
    }

    @Test
    void theSamePersonCannotPrepareAndApproveEvenWithBothRoles() {
        RepairCase prepared = opened().claim(AISHA, T0, LEASE)
                .prepared(AISHA, RepairCase.Action.RESOLVE_SETTLED, null, "hub settled", "rhc_1", T0.plusSeconds(60));
        assertThatThrownBy(() -> prepared.approved(ALSO_BOTH, RepairCase.Outcome.SETTLED, T0.plusSeconds(120)))
                .isInstanceOfSatisfying(RepairRefused.class, e -> assertThat(e.code()).isEqualTo("FOUR_EYES_REQUIRED"));
        RepairCase done = prepared.approved(DANIEL, RepairCase.Outcome.SETTLED, T0.plusSeconds(120));
        assertThat(done.status()).isEqualTo(RepairCase.Status.DONE);
        assertThat(done.decidedBy()).isEqualTo("daniel");
    }

    @Test
    void aDecisionCountsOnlyForTheVersionThatWasRead() {
        RepairCase c = opened();
        assertThat(c.asRead(null)).isSameAs(c);
        assertThat(c.asRead(c.version())).isSameAs(c);
        assertThatThrownBy(() -> c.asRead(c.version() + 1)).isInstanceOfSatisfying(RepairRefused.class, e -> {
            assertThat(e.code()).isEqualTo("VERSION_CONFLICT");
            assertThat(e.type()).isEqualTo(RepairRefused.Type.OUT_OF_DATE);
        });
    }
}
