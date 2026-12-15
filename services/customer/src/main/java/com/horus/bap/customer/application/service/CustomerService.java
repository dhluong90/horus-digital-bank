package com.horus.bap.customer.application.service;

import com.horus.bap.customer.application.port.in.AlertUseCase;
import com.horus.bap.customer.application.port.in.PartyQuery;
import com.horus.bap.customer.application.port.out.CustomerStore;
import com.horus.bap.customer.application.port.out.EventPublisher;
import com.horus.bap.customer.application.port.out.NotificationPort;
import com.horus.bap.customer.domain.model.AccountRelationship;
import com.horus.bap.customer.domain.model.Alert;
import com.horus.bap.customer.domain.model.Contact;
import com.horus.bap.customer.domain.model.Party;
import com.horus.bap.customer.domain.model.Payee;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.function.Supplier;

public class CustomerService implements PartyQuery, AlertUseCase {

    private final CustomerStore store;
    private final NotificationPort notify;
    private final EventPublisher events;
    private final Supplier<String> alertIds;
    private final ContactSettings contact;

    public CustomerService(CustomerStore store, NotificationPort notify, EventPublisher events,
                           Supplier<String> alertIds, ContactSettings contact) {
        this.contact = contact;
        this.store = store;
        this.notify = notify;
        this.events = events;
        this.alertIds = alertIds;
    }

    @Override
    public Party factsOf(String tenantId, String partyId) {
        return store.party(tenantId, partyId)
                .orElseThrow(() -> new NotFound("PARTY_NOT_FOUND", "Party " + partyId + " not found"));
    }

    @Override
    public Contact contactOf(String tenantId, String partyId) {
        Party party = factsOf(tenantId, partyId);
        if (party.mobile() == null || party.mobile().isBlank()) {
            throw new NotFound("CONTACT_NOT_FOUND", "No mobile number on file for party " + partyId);
        }
        return new Contact(partyId, PhoneMask.mask(party.mobile(), contact.visiblePrefix(), contact.visibleSuffix()), contact.bankName());
    }

    @Override
    public AccountRelationship relationshipOf(String tenantId, String partyId, String accountId) {
        return store.accountRelationship(tenantId, partyId, accountId)
                .orElseGet(() -> AccountRelationship.unlinked(tenantId, partyId, accountId));
    }

    @Override
    public List<AccountRelationship> relationshipsOf(String tenantId, String partyId) {
        return store.accountRelationshipsOfParty(tenantId, partyId);
    }

    @Override
    public List<Payee> payeesOf(String tenantId, String partyId) {
        return store.payeesOfParty(tenantId, partyId);
    }

    @Override
    public Payee payeeFacts(String tenantId, String payeeId) {
        return store.payee(tenantId, payeeId)
                .orElseThrow(() -> new NotFound("PAYEE_NOT_FOUND", "Payee " + payeeId + " not found"));
    }

    @Override
    public Alert send(SendAlert c) {
        NotificationPort.NotificationReceipt receipt;
        try {
            receipt = notify.send(c.key(), new NotificationPort.NotificationCommand(
                    c.partyId(), c.channel(), c.event(), c.template(), c.message(),
                    c.amount(), c.payeeNameMasked(), c.reference()));
        } catch (NotificationPort.NotifyUnavailableException e) {
            throw new NotifyDown("The notification gateway is unavailable. Retry later.", e);
        }
        Alert sent = new Alert(c.tenantId(), alertIds.get(), c.partyId(), c.channel(), c.event(), c.template(),
                c.message(), c.amount(), c.payeeNameMasked(), c.reference(), Alert.Status.SENT,
                receipt.notificationId(), receipt.sentAt());
        store.insertAlert(sent);
        Map<String, Object> payload = new LinkedHashMap<>();
        payload.put("alertId", sent.alertId());
        payload.put("partyId", sent.partyId());
        payload.put("channel", sent.channel());
        payload.put("status", sent.status().name());
        payload.put("providerNotificationId", receipt.notificationId());
        events.publish(c.tenantId(), "customer.alert.sent.v1", sent.alertId(), c.correlationId(), payload);
        return sent;
    }
}
