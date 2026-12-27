package com.horus.bap.payments.application.service;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

import com.horus.bap.payments.application.port.out.ControlStore;
import com.horus.bap.payments.application.port.out.KillSwitchStore;
import com.horus.bap.payments.domain.model.PaymentBlock;
import java.time.Instant;
import java.util.List;
import java.util.Map;
import java.util.Set;
import org.junit.jupiter.api.Test;

/** The end of a block is set by the database clock and judged by it, whatever the clock of the replica says. */
class ControlGateServiceTest {

    @Test
    void aReplicaWhoseClockRunsAheadLetsNoPaymentThroughBeforeTheBlockEnds() {
        Instant start = Instant.parse("2026-11-29T01:00:00Z");
        ControlStore controls = mock(ControlStore.class);
        when(controls.findEffectiveCandidateBlocks("bank-a", "C-1001")).thenReturn(List.of(
            PaymentBlock.create("bank-a", "blk_1", "C-1001", null, "Scam alert", "op-maker", start, start.plusSeconds(600))));
        ControlGateService gate = new ControlGateService(controls, mock(KillSwitchStore.class),
            new SwitchTypes(Set.of("SG_P2P"), Map.of(), Set.of()));

        when(controls.now()).thenReturn(start.plusSeconds(599));
        assertThat(gate.refusal("bank-a", "C-1001", "SG_P2P").map(r -> r.code())).contains("PAYMENT_BLOCKED");
        when(controls.now()).thenReturn(start.plusSeconds(600));
        assertThat(gate.refusal("bank-a", "C-1001", "SG_P2P")).isEmpty();
    }

    /** Almost every order: no block, so no extra query for the time. */
    @Test
    void theDatabaseIsAskedForTheTimeOnlyWhenThereIsABlockToJudge() {
        ControlStore controls = mock(ControlStore.class);
        ControlGateService gate = new ControlGateService(controls, mock(KillSwitchStore.class),
            new SwitchTypes(Set.of("SG_P2P"), Map.of(), Set.of()));

        assertThat(gate.refusal("bank-a", "C-1001", "SG_P2P")).isEmpty();
        verify(controls, never()).now();
    }
}
