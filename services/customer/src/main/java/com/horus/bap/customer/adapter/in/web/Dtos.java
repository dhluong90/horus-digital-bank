package com.horus.bap.customer.adapter.in.web;

import com.horus.bap.customer.domain.model.Party;

final class Dtos {

    private Dtos() {
    }

    record PartyPaymentFactsDto(String partyId, String fullName, String status, String kycState, String segment,
                                boolean restricted, String channel) {
        static PartyPaymentFactsDto of(Party p) {
            return new PartyPaymentFactsDto(p.partyId(), p.fullName(), p.status(), p.kycState(), p.segment(),
                    p.restricted(), p.channel());
        }
    }
}
