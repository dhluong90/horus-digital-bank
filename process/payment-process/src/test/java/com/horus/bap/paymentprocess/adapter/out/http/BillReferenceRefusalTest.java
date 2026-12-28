package com.horus.bap.paymentprocess.adapter.out.http;

import static org.assertj.core.api.Assertions.assertThat;

import org.junit.jupiter.api.Test;

/** #317: a wrong bill reference refused by payments ends the case REJECTED with its own reason; it must not raise an incident. */
class BillReferenceRefusalTest {

    @Test
    void aWrongBillReferenceIsARefusalOfTheOrderNotAnIncident() {
        assertThat(RestOrdersV2Gateway.PROXY_REFUSALS).contains("BILLER_REFERENCE_INVALID");
    }

    /** #740: payments already told the customer that this payment of a plan was not made, so its case ends and nobody repairs it. */
    @Test
    void aPaymentReportedAsMissedIsARefusalOfTheOrderNotAnIncident() {
        assertThat(RestOrdersV2Gateway.PROXY_REFUSALS).contains("OCCURRENCE_REPORTED_MISSED");
    }

    /** #740: the date is not the plan's, or the plan was never confirmed: trying again changes nothing, so the case ends REJECTED. */
    @Test
    void aPaymentThatDoesNotMatchItsPlanOrWasNeverConfirmedIsARefusalOfTheOrderNotAnIncident() {
        assertThat(RestOrdersV2Gateway.PROXY_REFUSALS).contains("OCCURRENCE_MISMATCH", "APPROVAL_MISSING");
    }

    /** #695: a PayNow kind the payment type does not take is refused when the order is created, so the case ends REFUSED. */
    @Test
    void aPayeeKindTheTypeDoesNotTakeIsARefusalOfTheOrderNotAnIncident() {
        assertThat(RestOrdersV2Gateway.PROXY_REFUSALS).contains("PROXY_KIND_NOT_ALLOWED");
    }
}
