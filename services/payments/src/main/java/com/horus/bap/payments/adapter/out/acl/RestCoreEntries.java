package com.horus.bap.payments.adapter.out.acl;

import com.horus.bap.commons.money.Money;
import com.horus.bap.commons.web.ServiceTokenProvider;
import com.horus.bap.payments.application.port.out.CoreAccounts.CoreUnavailable;
import com.horus.bap.payments.application.port.out.CoreEntries;
import java.time.Duration;
import java.time.Instant;
import java.time.LocalDate;
import java.util.List;
import java.util.Optional;
import org.springframework.web.client.ResourceAccessException;
import org.springframework.web.client.RestClient;
import org.springframework.web.client.RestClientResponseException;

/**
 * {@code GET /core/v1/accounts/{accountId}/entries} of {@code core-acl} (libs/adapter-sdk/api/core-acl.yaml 1.4.0). The customer
 * goes with every call so core-acl checks the owner. Nothing is stored; an answer that holds a name or a note is not logged.
 */
public class RestCoreEntries implements CoreEntries {

    private final RestClient client;
    private final ServiceTokenProvider tokens;

    public RestCoreEntries(RestClient.Builder builder, String baseUrl, Duration connectTimeout, Duration readTimeout,
                           ServiceTokenProvider tokens) {
        this.client = AclClients.client(builder, baseUrl, connectTimeout, readTimeout);
        this.tokens = tokens;
    }

    record MoneyReply(String currency, Long amountMinor) {
        Money toMoney() {
            return Money.ofMinor(currency, amountMinor);
        }
    }

    record EntryReply(String entryId, String accountId, String direction, MoneyReply amount, String entryType, LocalDate bookingDate,
                      LocalDate valueDate, Instant postedAt, String reference, String endToEndId, String counterpartyNameMasked,
                      String payerNote, String description) {
    }

    record PageReply(List<EntryReply> data, String nextCursor, Boolean hasNext, LocalDate earliestAvailableDate) {
    }

    @Override
    public Optional<Page> list(String tenantId, String customerId, String accountId, LocalDate from, String reference, String cursor,
                               int limit) {
        if (customerId == null || customerId.isBlank()) {
            // The contract leaves customerId optional, but payments always names the owner: an entries read with no owner is a bug here.
            throw new IllegalArgumentException("an entries read always names the customer");
        }
        try {
            PageReply p = client.get().uri(u -> {
                u.path("/core/v1/accounts/{accountId}/entries").queryParam("customerId", customerId).queryParam("limit", limit);
                if (from != null) {
                    u.queryParam("from", from);
                }
                if (reference != null) {
                    u.queryParam("reference", reference);
                }
                if (cursor != null) {
                    u.queryParam("cursor", cursor);
                }
                return u.build(accountId);
            }).headers(h -> AclClients.headers(h, tokens, tenantId, null)).retrieve().body(PageReply.class);
            if (p == null || p.data() == null) {
                throw new CoreUnavailable("core-acl answered entries without a page", null);
            }
            List<Entry> entries = p.data().stream().map(e -> new Entry(e.entryId(), e.accountId(), e.direction(), e.amount().toMoney(),
                    e.entryType(), e.bookingDate(), e.valueDate(), e.postedAt(), e.reference(), e.endToEndId(),
                    e.counterpartyNameMasked(), e.payerNote(), e.description())).toList();
            return Optional.of(new Page(entries, p.nextCursor(), Boolean.TRUE.equals(p.hasNext()), p.earliestAvailableDate()));
        } catch (RestClientResponseException e) {
            if (e.getStatusCode().value() == 404) {
                return Optional.empty();
            }
            if (e.getStatusCode().value() == 422) {
                throw new IllegalArgumentException("core-acl refused the cursor or the date range");
            }
            throw new CoreUnavailable("core-acl answered " + e.getStatusCode().value(), null);
        } catch (ResourceAccessException e) {
            throw new CoreUnavailable("core-acl did not answer", e);
        }
    }
}
