package com.horus.bap.paymentprocess.adapter.out.http;

import static org.assertj.core.api.Assertions.assertThat;

import org.junit.jupiter.api.Test;

/** #317: a wrong bill reference refused by payments ends the case REJECTED with its own reason; it must not raise an incident. */
class BillReferenceRefusalTest {

    @Test
    void aWrongBillReferenceIsARefusalOfTheOrderNotAnIncident() {
        assertThat(RestOrdersV2Gateway.PROXY_REFUSALS).contains("BILLER_REFERENCE_INVALID");
    }

    /** #695: a PayNow kind the payment type does not take is refused when the order is created, so the case ends REFUSED. */
    @Test
    void aPayeeKindTheTypeDoesNotTakeIsARefusalOfTheOrderNotAnIncident() {
        assertThat(RestOrdersV2Gateway.PROXY_REFUSALS).contains("PROXY_KIND_NOT_ALLOWED");
    }
}
