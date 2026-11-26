package com.horus.bap.paymentsbff.domain.model;

import java.util.List;

/** Answer of the skeleton ping chain: who answered and what it reached below it. */
public record PingReply(String service, List<PingReply> downstream) {

    public PingReply {
        downstream = List.copyOf(downstream);
    }
}
