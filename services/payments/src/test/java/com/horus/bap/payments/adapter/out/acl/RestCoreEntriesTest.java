package com.horus.bap.payments.adapter.out.acl;

import static org.assertj.core.api.Assertions.assertThatThrownBy;

import java.time.Duration;
import org.junit.jupiter.api.Test;
import org.springframework.web.client.RestClient;

/** Payments always names the customer when it reads entries from core-acl (An M3); a read with no owner never leaves the service. */
class RestCoreEntriesTest {

    @Test
    void anEntriesReadWithoutACustomerIsRefusedBeforeAnyCall() {
        RestCoreEntries core = new RestCoreEntries(RestClient.builder(), "http://127.0.0.1:1", Duration.ofMillis(100), Duration.ofMillis(100), null);
        for (String none : new String[] {null, "", "  "}) {
            assertThatThrownBy(() -> core.list("bank-a", none, "100-200001-1", null, null, null, 20))
                    .isInstanceOf(IllegalArgumentException.class);
        }
    }
}
