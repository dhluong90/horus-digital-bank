package com.horus.bap.payments.adapter.out.acl;

import static org.assertj.core.api.Assertions.assertThat;

import java.time.Instant;
import org.junit.jupiter.api.Test;

class ProxyReplyNameNeverPrintedTest {

    /** #548: the hub's proxy reply carries the registered name; its text must not. */
    @Test
    void theHubProxyReplyDoesNotPrintTheRegisteredName() {
        var reply = new RestPaymentHub.ProxyReply("pxl_1", "T** W** M***", "DBSSGSG", Instant.parse("2026-12-01T00:00:00Z"), "Tan Wei Ming");

        assertThat(reply.toString()).doesNotContain("Tan Wei Ming").contains("pxl_1");
    }
}
