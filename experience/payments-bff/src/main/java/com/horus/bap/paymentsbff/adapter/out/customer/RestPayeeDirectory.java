package com.horus.bap.paymentsbff.adapter.out.customer;

import com.fasterxml.jackson.annotation.JsonIgnoreProperties;
import com.horus.bap.commons.web.ServiceTokenProvider;
import com.horus.bap.paymentsbff.adapter.out.UpstreamErrors;
import com.horus.bap.paymentsbff.application.port.out.PayeeDirectory;
import com.horus.bap.paymentsbff.domain.model.Payee;
import java.time.Instant;
import java.util.List;
import java.util.Optional;
import org.springframework.web.client.ResourceAccessException;
import org.springframework.web.client.RestClient;
import org.springframework.web.client.RestClientResponseException;
import tools.jackson.databind.ObjectMapper;

/** Reads and changes payees in the customer service, with this service's token and the customer in a verified header (#48). */
public class RestPayeeDirectory implements PayeeDirectory {

    /** The one-time step-up token for this call only; the customer service spends it. */
    static final String STEP_UP_HEADER = "X-Step-Up-Token";

    private final RestClient client;
    private final ObjectMapper json;
    private final ServiceTokenProvider tokens;

    public RestPayeeDirectory(RestClient client, ObjectMapper json, ServiceTokenProvider tokens) {
        this.client = client;
        this.json = json;
        this.tokens = tokens;
    }

    @JsonIgnoreProperties(ignoreUnknown = true)
    record PayeeDto(String payeeId, String partyId, String name, String accountId, String bankCode, String proxyType, String proxyValue,
                    boolean thirdParty, Instant addedAt, Boolean newPayee) {
        Payee toDomain() {
            // A record without the flag is read as new: only an explicit false lowers the step-up.
            return new Payee(payeeId, partyId, name, accountId, bankCode, proxyType, proxyValue, thirdParty, addedAt, !Boolean.FALSE.equals(newPayee));
        }
    }

    @JsonIgnoreProperties(ignoreUnknown = true)
    record PayeeList(List<PayeeDto> data) {
    }

    @Override
    public List<Payee> list(String tenantId, String partyId) {
        try {
            return client.get().uri("/api/v1/parties/{partyId}/payees", partyId).headers(h -> tokens.apply(h, tenantId, partyId))
                    .retrieve().body(PayeeList.class).data().stream().map(PayeeDto::toDomain).toList();
        } catch (RestClientResponseException e) {
            throw UpstreamErrors.of(e, json);
        } catch (ResourceAccessException e) {
            throw UpstreamErrors.unreachable(e);
        }
    }

    @Override
    public Optional<Payee> find(String tenantId, String partyId, String payeeId) {
        try {
            return Optional.of(client.get().uri("/api/v1/payees/{id}/facts", payeeId).headers(h -> tokens.apply(h, tenantId, partyId))
                    .retrieve().body(PayeeDto.class).toDomain());
        } catch (RestClientResponseException e) {
            if (e.getStatusCode().value() == 404) {
                return Optional.empty();
            }
            throw UpstreamErrors.of(e, json);
        } catch (ResourceAccessException e) {
            throw UpstreamErrors.unreachable(e);
        }
    }

    @Override
    public Payee add(String tenantId, String partyId, String idempotencyKey, String stepUpToken, NewPayee p) {
        try {
            return client.post().uri("/api/v1/parties/{partyId}/payees", partyId).headers(h -> tokens.apply(h, tenantId, partyId))
                    .header("Idempotency-Key", idempotencyKey).header(STEP_UP_HEADER, stepUpToken)
                    .contentType(org.springframework.http.MediaType.APPLICATION_JSON).body(p)
                    .retrieve().body(PayeeDto.class).toDomain();
        } catch (RestClientResponseException e) {
            throw UpstreamErrors.of(e, json);
        } catch (ResourceAccessException e) {
            throw UpstreamErrors.unreachable(e);
        }
    }

    @Override
    public Payee rename(String tenantId, String partyId, String idempotencyKey, String stepUpToken, String payeeId, String name) {
        try {
            return client.post().uri("/api/v1/parties/{partyId}/payees/{id}:rename", partyId, payeeId).headers(h -> tokens.apply(h, tenantId, partyId))
                    .header("Idempotency-Key", idempotencyKey).header(STEP_UP_HEADER, stepUpToken)
                    .contentType(org.springframework.http.MediaType.APPLICATION_JSON).body(java.util.Map.of("name", name))
                    .retrieve().body(PayeeDto.class).toDomain();
        } catch (RestClientResponseException e) {
            throw UpstreamErrors.of(e, json);
        } catch (ResourceAccessException e) {
            throw UpstreamErrors.unreachable(e);
        }
    }

    @Override
    public Payee delete(String tenantId, String partyId, String idempotencyKey, String stepUpToken, String payeeId) {
        try {
            return client.delete().uri("/api/v1/parties/{partyId}/payees/{id}", partyId, payeeId).headers(h -> tokens.apply(h, tenantId, partyId))
                    .header("Idempotency-Key", idempotencyKey).header(STEP_UP_HEADER, stepUpToken)
                    .retrieve().body(PayeeDto.class).toDomain();
        } catch (RestClientResponseException e) {
            throw UpstreamErrors.of(e, json);
        } catch (ResourceAccessException e) {
            throw UpstreamErrors.unreachable(e);
        }
    }
}
