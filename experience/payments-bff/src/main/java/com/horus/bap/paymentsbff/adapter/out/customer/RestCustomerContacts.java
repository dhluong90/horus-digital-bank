package com.horus.bap.paymentsbff.adapter.out.customer;

import com.fasterxml.jackson.annotation.JsonIgnoreProperties;
import com.horus.bap.commons.web.ServiceTokenProvider;
import com.horus.bap.paymentsbff.application.port.out.CustomerContacts;
import com.horus.bap.paymentsbff.domain.model.CallBackContact;
import java.util.Optional;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.web.client.RestClient;
import org.springframework.web.client.RestClientException;

/**
 * Reads the customer's call-back contact from the customer service's API (it owns the number and masks it; this service never sees the
 * full number and shares no database). Like the other reads of the customer service it carries this service's token and the customer in
 * a verified header until #456 (ADR-0011). A failure is not an error for the caller: the hold screen shows its times without a number.
 */
public class RestCustomerContacts implements CustomerContacts {

    private static final Logger LOG = LoggerFactory.getLogger(RestCustomerContacts.class);

    private final RestClient client;
    private final ServiceTokenProvider tokens;

    public RestCustomerContacts(RestClient client, ServiceTokenProvider tokens) {
        this.client = client;
        this.tokens = tokens;
    }

    @JsonIgnoreProperties(ignoreUnknown = true)
    record Contact(String mobileMasked, String bankName) {
    }

    @Override
    public Optional<CallBackContact> find(String tenantId, String partyId) {
        try {
            Contact c = client.get().uri("/api/v1/parties/{partyId}/contact", partyId).headers(h -> tokens.apply(h, tenantId, partyId))
                    .retrieve().body(Contact.class);
            if (c == null || c.mobileMasked() == null || c.mobileMasked().isBlank() || c.bankName() == null || c.bankName().isBlank()) {
                return Optional.empty();
            }
            return Optional.of(new CallBackContact(c.mobileMasked(), c.bankName()));
        } catch (RestClientException e) {
            // 404 (no number on file), 4xx, 5xx or unreachable: the number line is left out; the cause is logged without the party.
            LOG.warn("call-back contact not available: {}", e.getClass().getSimpleName());
            return Optional.empty();
        }
    }
}
