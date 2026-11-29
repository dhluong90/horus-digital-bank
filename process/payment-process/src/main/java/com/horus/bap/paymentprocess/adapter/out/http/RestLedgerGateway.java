package com.horus.bap.paymentprocess.adapter.out.http;

import com.fasterxml.jackson.annotation.JsonInclude;
import com.horus.bap.commons.money.Money;
import com.horus.bap.commons.web.ServiceTokenProvider;
import com.horus.bap.paymentprocess.adapter.out.http.HttpSupport.MoneyDto;
import com.horus.bap.paymentprocess.adapter.out.http.HttpSupport.Problem;
import com.horus.bap.paymentprocess.application.port.out.DownstreamUnavailableException;
import com.horus.bap.paymentprocess.application.port.out.LedgerGateway;
import java.time.Instant;
import java.util.List;
import java.util.Optional;
import org.springframework.web.client.HttpClientErrorException;
import org.springframework.web.client.RestClient;
import org.springframework.web.client.RestClientResponseException;

public class RestLedgerGateway implements LedgerGateway {

    private final RestClient client;
    private final ServiceTokenProvider tokens;

    public RestLedgerGateway(RestClient.Builder builder, DownstreamProperties props, ServiceTokenProvider tokens) {
        this.client = HttpSupport.client(builder, props.ledgerUrl(), props);
        this.tokens = tokens;
    }

    record HoldBody(String paymentId, String accountId, MoneyDto amount) {
    }

    record HoldReply(String holdId, String status, Instant expiresAt) {
    }

    @JsonInclude(JsonInclude.Include.NON_NULL)
    record CaptureBody(String creditAccountId, String scheme) {
    }

    record AccountFactsReply(String accountId, String partyId, String currency, String status,
                             String productCode, List<String> restrictions) {
    }

    @Override
    public Optional<AccountFacts> accountFacts(String tenantId, String accountId) {
        try {
            AccountFactsReply r = HttpSupport.call("ledger", () -> client.get()
                    .uri("/api/v1/accounts/{accountId}/facts", accountId)
                    .headers(h -> HttpSupport.headers(h, tokens, tenantId, null, null))
                    .retrieve()
                    .body(AccountFactsReply.class));
            if (r == null) {
                return Optional.empty();
            }
            List<String> restrictions = r.restrictions() == null ? List.of() : List.copyOf(r.restrictions());
            return Optional.of(new AccountFacts(
                    r.accountId(), r.partyId(), r.currency(), r.status(), r.productCode(), restrictions));
        } catch (HttpClientErrorException.NotFound e) {
            return Optional.empty();
        }
    }

    record JournalReply(String journalId, String postingScheme, String status, String coreSyncStatus, String coreReference) {
    }

    @Override
    public HoldResult placeHold(String tenantId, String key, String paymentId, String accountId, Money amount) {
        try {
            HoldReply r = HttpSupport.call("ledger", () -> client.post().uri("/api/v1/holds")
                    .headers(h -> HttpSupport.headers(h, tokens, tenantId, null, key))
                    .body(new HoldBody(paymentId, accountId, MoneyDto.of(amount))).retrieve().body(HoldReply.class));
            boolean standIn = "STAND_IN".equalsIgnoreCase(r.status()) || "STAND_IN_HELD".equalsIgnoreCase(r.status());
            return new HoldResult.Held(r.holdId(), r.expiresAt(), standIn);
        } catch (DownstreamUnavailableException e) {
            if (e.getCause() instanceof RestClientResponseException re && re.getStatusCode().value() == 503) {
                Problem p = re.getResponseBodyAs(Problem.class);
                if (p != null && "CORE_UNAVAILABLE".equals(p.code())) {
                    return new HoldResult.Refused("CORE_UNAVAILABLE", "The bank core is not available. Nothing was changed.");
                }
            }
            throw e;
        } catch (RestClientResponseException e) {
            Problem p = e.getResponseBodyAs(Problem.class);
            if (e.getStatusCode().value() == 409 && p != null && "IDEMPOTENCY_IN_FLIGHT".equals(p.code())) {
                throw new DownstreamUnavailableException("ledger is busy with the same request", e);
            }
            if (e.getStatusCode().value() == 422 || e.getStatusCode().value() == 404) {
                return new HoldResult.Refused(p == null || p.code() == null ? "HOLD_REFUSED" : p.code(),
                        p == null || p.detail() == null ? "The ledger refused the hold." : p.detail());
            }
            throw e;
        }
    }

    @Override
    public String capture(String tenantId, String key, String holdId, String creditAccountId) {
        return captureWithScheme(tenantId, key, holdId, creditAccountId, null).journalId();
    }

    @Override
    public PostingResult captureWithScheme(String tenantId, String key, String holdId,
                                           String creditAccountId, String scheme) {
        try {
            JournalReply r = HttpSupport.call("ledger", () -> client.post().uri("/api/v1/holds/" + holdId + ":capture")
                    .headers(h -> HttpSupport.headers(h, tokens, tenantId, null, key))
                    .body(new CaptureBody(creditAccountId, scheme)).retrieve().body(JournalReply.class));
            String outcome = resolvePostingOutcome(r.status(), r.coreSyncStatus());
            return new PostingResult(
                    outcome,
                    r.journalId(),
                    r.coreReference() == null ? "" : r.coreReference(),
                    r.postingScheme() == null ? (scheme == null ? "" : scheme) : r.postingScheme());
        } catch (RestClientResponseException e) {
            Problem p = e.getResponseBodyAs(Problem.class);
            if (e.getStatusCode().value() == 409 && p != null && "IDEMPOTENCY_IN_FLIGHT".equals(p.code())) {
                throw new DownstreamUnavailableException("ledger is busy with the same request", e);
            }
            throw e;
        }
    }

    private static String resolvePostingOutcome(String status, String coreSyncStatus) {
        if ("STAND_IN_PENDING".equalsIgnoreCase(status) || "STAND_IN_PENDING".equalsIgnoreCase(coreSyncStatus)) {
            return "STAND_IN_PENDING";
        }
        if ("SYNC_PENDING".equalsIgnoreCase(status) || "PENDING".equalsIgnoreCase(coreSyncStatus)) {
            return "SYNC_PENDING";
        }
        if ("SUSPENSE".equalsIgnoreCase(status)) {
            return "SUSPENSE";
        }
        return "POSTED";
    }
}
