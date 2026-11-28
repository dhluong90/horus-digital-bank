package com.horus.bap.customer.adapter.in.web;

import com.horus.bap.customer.domain.model.AccountRelationship;
import com.horus.bap.customer.domain.model.Party;
import com.horus.bap.customer.domain.model.Payee;
import java.time.Instant;
import java.util.List;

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

    record AccountRelationshipDto(String partyId, String accountId, boolean linked, String relationshipType,
                                  String mandateType, boolean canDebit) {
        static AccountRelationshipDto of(AccountRelationship r) {
            return new AccountRelationshipDto(r.partyId(), r.accountId(), r.linked(),
                    r.relationshipType(), r.mandateType(), r.canDebit());
        }
    }

    record PayeeDto(String payeeId, String partyId, String name, String accountId, String bankCode,
                    String proxyType, String proxyValue, boolean thirdParty, Instant addedAt) {
        static PayeeDto of(Payee p) {
            return new PayeeDto(p.payeeId(), p.partyId(), p.name(), p.accountId(), p.bankCode(),
                    p.proxyType(), p.proxyValue(), p.thirdParty(), p.addedAt());
        }
    }

    record PayeeList(List<PayeeDto> data) {
    }
}
