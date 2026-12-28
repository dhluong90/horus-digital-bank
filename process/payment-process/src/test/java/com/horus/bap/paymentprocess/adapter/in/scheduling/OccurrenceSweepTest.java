package com.horus.bap.paymentprocess.adapter.in.scheduling;

import static org.mockito.ArgumentMatchers.anyInt;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.times;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

import com.horus.bap.paymentprocess.application.service.OccurrenceStarter;
import java.time.Duration;
import org.junit.jupiter.api.Test;

/** After an outage on a plan morning, one run makes up all missed payments; while the bank is still out, a run asks once (#744). */
class OccurrenceSweepTest {

    private final OccurrenceStarter starter = mock(OccurrenceStarter.class);
    private final OccurrenceSweep sweep = new OccurrenceSweep(starter, Duration.ofMinutes(1), mock(UnstartedOccurrencesGauge.class));

    @Test
    void oneRunGoesOnWhilePaymentsStart() {
        when(starter.recover(anyInt())).thenReturn(50, 50, 12, 0);
        sweep.run();
        verify(starter, times(4)).recover(50);
    }

    @Test
    void aRunThatStartsNothingWaitsForTheNext() {
        when(starter.recover(anyInt())).thenReturn(0);
        sweep.run();
        verify(starter, times(1)).recover(50);
    }
}
