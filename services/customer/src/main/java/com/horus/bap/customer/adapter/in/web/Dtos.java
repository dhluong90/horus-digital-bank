package com.horus.bap.customer.adapter.in.web;

import com.horus.bap.commons.money.Money;
import com.horus.bap.customer.domain.model.AccountRelationship;
import com.horus.bap.customer.domain.model.Alert;
import com.horus.bap.customer.domain.model.Party;
import com.horus.bap.customer.domain.model.Payee;
import java.time.Instant;
import java.util.List;

final class Dtos {

    private Dtos() {
    }

    record MoneyDto(String currency, long amountMinor) {
        static MoneyDto of(Money m) {
            return m == null ? null : new MoneyDto(m.currency().getCurrencyCode(), m.minorUnits());
        }

        Money toMoney() {
            return Money.ofMinor(currency, amountMinor);
        }
    }

    record PartyPaymentFactsDto(String partyId, String fullName, String status, String kycState, String segment,
                                boolean restricted, String channel) {
        static PartyPaymentFactsDto of(Party p) {
            return new PartyPaymentFactsDto(p.partyId(), p.fullName(), p.status(), p.kycState(), p.segment(),
                    p.restricted(), p.channel());
        }
    }

    /** The mobile number masked, never in full, and the bank's name (#304). */
    record ContactDto(String partyId, String mobileMasked, String bankName) {
        static ContactDto of(com.horus.bap.customer.domain.model.Contact c) {
            return new ContactDto(c.partyId(), c.mobileMasked(), c.bankName());
        }
    }

    record AccountRelationshipDto(String partyId, String accountId, boolean linked, String relationshipType,
                                  String mandateType, boolean canDebit) {
        static AccountRelationshipDto of(AccountRelationship r) {
            return new AccountRelationshipDto(r.partyId(), r.accountId(), r.linked(),
                    r.relationshipType(), r.mandateType(), r.canDebit());
        }
    }

    record AccountRelationshipList(List<AccountRelationshipDto> data) {
    }

    record PayeeDto(String payeeId, String partyId, String name, String accountId, String bankCode,
                    String proxyType, String proxyValue, boolean thirdParty, Instant addedAt, boolean newPayee, Instant firstPaidAt) {
        static PayeeDto of(Payee p) {
            return new PayeeDto(p.payeeId(), p.partyId(), p.name(), p.accountId(), p.bankCode(),
                    p.proxyType(), p.proxyValue(), p.thirdParty(), p.addedAt(), p.isNew(), p.firstPaidAt());
        }
    }

    /** The new payee. The party is the path, which must be the caller; the body never names another customer. */
    record AddPayeeRequest(String name, String accountId, String bankCode, String proxyType, String proxyValue) {
    }

    record RenamePayeeRequest(String name) {
    }

    record PayeeList(List<PayeeDto> data) {
    }

    record AlertRequest(String partyId, String channel, String event, String template, String message,
                        MoneyDto amount, String payeeNameMasked, String reference) {
    }

    record AlertDto(String alertId, String partyId, String channel, String event, String template, String message,
                    MoneyDto amount, String payeeNameMasked, String reference, String status,
                    String providerNotificationId, Instant sentAt) {
        static AlertDto of(Alert a) {
            return new AlertDto(a.alertId(), a.partyId(), a.channel(), a.event(), a.template(), a.message(),
                    MoneyDto.of(a.amount()), a.payeeNameMasked(), a.reference(), a.status().name(),
                    a.providerNotificationId(), a.sentAt());
        }
    }
}
