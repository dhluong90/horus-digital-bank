package com.horus.bap.paymentprocess.application.service;

import static org.junit.jupiter.api.Assertions.assertEquals;

import com.horus.bap.paymentprocess.application.port.out.DownstreamPingPort;
import com.horus.bap.paymentprocess.domain.model.PingReply;
import java.util.List;
import org.junit.jupiter.api.Test;

class PingServiceTest {

    @Test
    void answersWithItsOwnNameWhenNothingIsBelow() {
        PingReply reply = new PingService(List.of()).ping();
        assertEquals("payment-process", reply.service());
        assertEquals(List.of(), reply.downstream());
    }

    @Test
    void nestsWhatItReachesBelow() {
        DownstreamPingPort below = () -> new PingReply("below", List.of());
        PingReply reply = new PingService(List.of(below)).ping();
        assertEquals("below", reply.downstream().get(0).service());
    }
}
