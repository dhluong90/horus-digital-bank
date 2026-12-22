package com.horus.bap.payments.application.service;

import com.horus.bap.payments.application.port.in.HubAdvices;
import com.horus.bap.payments.application.port.in.RecallUseCase;
import com.horus.bap.payments.application.port.out.CoreAccounts;
import com.horus.bap.payments.application.port.out.Transactions;
import com.horus.bap.payments.domain.model.AccountFacts;
import java.time.Instant;
import java.util.Optional;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

/**
 * The hub events that are not an order status (#319, #321). A credit advice names an account and no order: the account's owner is
 * read from the core, and the alert is raised once per hub reference, so a repeat of the event (a new event id with the same
 * reference) changes nothing. An advice for an account the core does not know is logged without the account's number and dropped.
 */
public class HubAdviceService implements HubAdvices {

    private static final Logger LOG = LoggerFactory.getLogger(HubAdviceService.class);

    private final CoreAccounts accounts;
    private final AlertService alerts;
    private final RecallUseCase recalls;
    private final Transactions tx;

    public HubAdviceService(CoreAccounts accounts, AlertService alerts, RecallUseCase recalls, Transactions tx) {
        this.accounts = accounts;
        this.alerts = alerts;
        this.recalls = recalls;
        this.tx = tx;
    }

    @Override
    public boolean onCredit(Credit c) {
        String source = c.hubReference() != null && !c.hubReference().isBlank() ? c.hubReference() : c.hubMessageId();
        if (source == null || source.isBlank()) {
            LOG.warn("dropping credit advice {} with no hub reference or message id", c.eventId());
            return false;
        }
        Optional<AccountFacts> facts = accounts.facts(c.tenantId(), c.accountId());
        if (facts.isEmpty() || facts.get().partyId() == null) {
            LOG.warn("dropping credit advice {}: the core does not know the account or its customer", c.eventId());
            return false;
        }
        return tx.inTransaction(() -> alerts.creditReceived(c.tenantId(), facts.get().partyId(), c.accountId(), c.amount(), source, c.hubReference(),
                c.counterpartyNameMasked(), c.bookedAt(), c.correlationId()));
    }

    @Override
    public boolean onRecallAnswer(String tenantId, String eventId, String paymentId, String hubRecallId, boolean accepted,
                                  String reasonCode, Instant answeredAt, String correlationId) {
        return recalls.onHubAnswer(tenantId, eventId, paymentId, hubRecallId, accepted, reasonCode, answeredAt, correlationId);
    }
}
