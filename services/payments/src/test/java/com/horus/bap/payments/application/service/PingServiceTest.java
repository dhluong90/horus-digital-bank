package com.horus.bap.payments.application.service;

import static org.junit.jupiter.api.Assertions.assertEquals;

import com.horus.bap.payments.application.port.out.DownstreamPingPort;
import com.horus.bap.payments.domain.model.PingReply;
import java.util.List;
import org.junit.jupiter.api.Test;

class PingServiceTest {

    @Test
    void answersWithItsOwnNameWhenNothingIsBelow() {
        PingReply reply = new PingService(List.of()).ping();
        assertEquals("payments", reply.service());
        assertEquals(List.of(), reply.downstream());
    }

    @Test
    void nestsWhatItReachesBelow() {
        DownstreamPingPort below = () -> new PingReply("below", List.of());
        PingReply reply = new PingService(List.of(below)).ping();
        assertEquals("below", reply.downstream().get(0).service());
    }
}
