package com.horus.bap.paymenthubacl.adapter.in.web;

import static org.assertj.core.api.Assertions.assertThat;

import java.time.Instant;
import org.junit.jupiter.api.Test;

class ProxyNameNeverPrintedTest {

    /** #548: a record's default text would put the payee's registered name in a log line. */
    @Test
    void theProxyLookupReplyDoesNotPrintTheRegisteredName() {
        var dto = new HubDtos.ProxyLookupDto("pxl_1", "T** W** M***", "DBSSGSG", Instant.parse("2026-12-01T00:00:00Z"), "Tan Wei Ming");

        assertThat(dto.toString()).doesNotContain("Tan Wei Ming").contains("pxl_1");
    }
}
