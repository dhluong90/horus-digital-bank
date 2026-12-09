package com.horus.bap.paymenthubacl.domain.model;

import com.horus.bap.commons.money.Money;
import java.time.Instant;

/**
 * One status message from the hub, pushed or found by a poll. {@code hubMessageId} is the inbox key; a polled status has
 * a synthesised id {@code poll:{hubReference}:{status}:{sequence}}, and one found by a reconciliation's query
 * {@code query:{hubReference}:{status}:{sequence}}.
 */
public record HubMessage(String hubMessageId, String endToEndId, String hubReference, HubStatus status, String isoReasonCode,
                         Long hubSequence, Instant statusAt, Money returnedAmount, String returnReference, String recallId) {

    public static HubMessage status(String hubMessageId, String endToEndId, String hubReference, HubStatus status,
                                    String isoReasonCode, Long hubSequence, Instant statusAt) {
        return new HubMessage(hubMessageId, endToEndId, hubReference, status, isoReasonCode, hubSequence, statusAt, null, null, null);
    }

    public static String polledId(String hubReference, HubStatus status, Long hubSequence) {
        return "poll:" + hubReference + ":" + status + ":" + (hubSequence == null ? 0 : hubSequence);
    }

    public static String queriedId(String hubReference, HubStatus status, Long hubSequence) {
        return "query:" + hubReference + ":" + status + ":" + (hubSequence == null ? 0 : hubSequence);
    }
}
