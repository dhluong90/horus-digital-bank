package com.horus.bap.paymenthubacl.adapter.out.simulated;

import com.horus.bap.commons.money.Money;
import com.horus.bap.commons.web.ServiceTokenProvider;
import java.time.Duration;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.http.HttpHeaders;
import org.springframework.http.MediaType;
import org.springframework.http.client.SimpleClientHttpRequestFactory;
import org.springframework.web.client.RestClient;
import org.springframework.web.client.RestClientException;
import org.springframework.web.client.RestClientResponseException;

/**
 * {@link SimulatedCoreLink} over the core simulator's control API ({@code adapters/core-acl/api/simulator-control.yaml}):
 * {@code GET /core/v1/simulator/accounts/{id}} and {@code POST /core/v1/simulator/accounts/{id}/bookings}, with a service
 * token that holds {@code svc:core-acl.simulate} and the tenant in {@code X-Tenant-Id}. Bounded timeouts; the hub never
 * calls it while it holds a lock.
 */
public final class RestSimulatedCoreLink implements SimulatedCoreLink {

    private static final Logger LOG = LoggerFactory.getLogger(RestSimulatedCoreLink.class);
    private static final Set<String> BLOCKS_DEBIT = Set.of("DEBIT_BLOCKED", "DIGITAL_DEBIT_BLOCKED");

    private final RestClient client;
    private final ServiceTokenProvider tokens;

    public RestSimulatedCoreLink(RestClient.Builder builder, String baseUrl, Duration timeout, ServiceTokenProvider tokens) {
        SimpleClientHttpRequestFactory factory = new SimpleClientHttpRequestFactory();
        factory.setConnectTimeout(timeout);
        factory.setReadTimeout(timeout);
        this.client = builder.baseUrl(baseUrl).requestFactory(factory).build();
        this.tokens = tokens;
    }

    record AccountView(String accountId, String currency, String status, List<String> restrictions, long balanceMinor,
                       long availableMinor) {
    }

    @Override
    public FundsCheck checkFunds(String tenantId, String accountId, Money amount) {
        AccountView a;
        try {
            a = client.get().uri("/core/v1/simulator/accounts/{id}", accountId).headers(h -> headers(h, tenantId))
                    .retrieve().body(AccountView.class);
        } catch (RestClientResponseException e) {
            if (e.getStatusCode().value() == 404) {
                return new NotChecked("the core has no account " + accountId);
            }
            return new CoreUnreachable("core-acl answered " + e.getStatusCode().value());
        } catch (RestClientException e) {
            return new CoreUnreachable(e.getMessage());
        }
        if (a == null) {
            return new CoreUnreachable("core-acl answered without a body");
        }
        if (!"ACTIVE".equals(a.status()) || a.restrictions() != null && a.restrictions().stream().anyMatch(BLOCKS_DEBIT::contains)) {
            return new Blocked(a.status() + " " + a.restrictions());
        }
        if (!a.currency().equals(amount.currency().getCurrencyCode())) {
            return new NotChecked("the account is in " + a.currency());
        }
        return a.availableMinor() < amount.minorUnits() ? new Insufficient(a.availableMinor()) : new Sufficient();
    }

    @Override
    public AccountCheck checkAccount(String tenantId, String accountId, String currency) {
        AccountView a;
        try {
            a = client.get().uri("/core/v1/simulator/accounts/{id}", accountId).headers(h -> headers(h, tenantId))
                    .retrieve().body(AccountView.class);
        } catch (RestClientResponseException e) {
            return e.getStatusCode().value() == 404 ? AccountCheck.UNKNOWN : AccountCheck.UNREACHABLE;
        } catch (RestClientException e) {
            return AccountCheck.UNREACHABLE;
        }
        if (a == null || a.currency() == null) {
            return AccountCheck.UNREACHABLE;
        }
        return a.currency().equals(currency) ? AccountCheck.KNOWN : AccountCheck.OTHER_CURRENCY;
    }

    @Override
    public void debit(String tenantId, String accountId, Money amount, String reference, String holdId) {
        book(tenantId, accountId, amount, reference, "DEBIT", holdId, null);
    }

    @Override
    public void credit(String tenantId, String accountId, Money amount, String reference) {
        book(tenantId, accountId, amount, reference, "CREDIT", null, null);
    }

    @Override
    public void debit(String tenantId, String accountId, Money amount, String reference, String holdId, EntryDetail detail) {
        book(tenantId, accountId, amount, reference, "DEBIT", holdId, detail);
    }

    @Override
    public void credit(String tenantId, String accountId, Money amount, String reference, EntryDetail detail) {
        book(tenantId, accountId, amount, reference, "CREDIT", null, detail);
    }

    private void book(String tenantId, String accountId, Money amount, String reference, String direction, String holdId,
                      EntryDetail detail) {
        Map<String, Object> body = new LinkedHashMap<>();
        body.put("reference", reference);
        body.put("direction", direction);
        body.put("amount", Map.of("currency", amount.currency().getCurrencyCode(), "amountMinor", amount.minorUnits()));
        if (holdId != null) {
            body.put("holdId", holdId);
        }
        if (detail != null) {
            putIfSet(body, "entryType", detail.entryType());
            putIfSet(body, "counterpartyName", detail.counterpartyName());
            putIfSet(body, "endToEndId", detail.endToEndId());
        }
        // 201 booked, 200 already booked: both mean the core holds this booking once. A 409 is a poison booking (the
        // reference was booked with another body): retrying cannot help, so it is logged and dropped. Anything else
        // throws and is retried a bounded number of times by the hub.
        try {
            client.post().uri("/core/v1/simulator/accounts/{id}/bookings", accountId).headers(h -> headers(h, tenantId))
                    .contentType(MediaType.APPLICATION_JSON).body(body).retrieve().toBodilessEntity();
        } catch (RestClientResponseException e) {
            if (e.getStatusCode().value() == 409) {
                LOG.error("simulated core refused booking {} {} on {} of tenant {} as a conflict; dropped, not retried",
                        direction, reference, accountId, tenantId);
                return;
            }
            throw e;
        }
    }

    @Override
    public void advanceClock(String tenantId, Duration by) {
        client.post().uri("/core/v1/simulator/clock:advance").headers(h -> headers(h, tenantId))
                .contentType(MediaType.APPLICATION_JSON).body(Map.of("durationSeconds", by.toSeconds())).retrieve().toBodilessEntity();
    }

    private static void putIfSet(Map<String, Object> body, String key, String value) {
        if (value != null && !value.isBlank()) {
            body.put(key, value);
        }
    }

    private void headers(HttpHeaders h, String tenantId) {
        tokens.apply(h, tenantId, null);
    }
}
