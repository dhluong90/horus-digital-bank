package com.horus.bap.paymentsbff.adapter.out.payments;

import com.fasterxml.jackson.annotation.JsonIgnoreProperties;
import com.horus.bap.commons.money.Money;
import com.horus.bap.commons.web.ServiceTokenProvider;
import com.horus.bap.paymentsbff.adapter.out.UpstreamErrors;
import com.horus.bap.paymentsbff.application.port.out.MoneyLocksGateway;
import com.horus.bap.paymentsbff.domain.model.MoneyLock;
import com.horus.bap.paymentsbff.domain.model.MoneyLockAvailability;
import java.time.Instant;
import java.util.List;
import java.util.Map;
import org.springframework.http.ResponseEntity;
import org.springframework.web.client.ResourceAccessException;
import org.springframework.web.client.RestClient;
import org.springframework.web.client.RestClientResponseException;
import tools.jackson.databind.ObjectMapper;

/** Calls payments {@code /api/v1/money-locks}. Its codes are mapped by {@link UpstreamErrors}; no retry; the step-up token is never logged. */
public class RestMoneyLocksGateway implements MoneyLocksGateway {

    private final RestClient client;
    private final ObjectMapper json;
    private final ServiceTokenProvider tokens;

    public RestMoneyLocksGateway(RestClient client, ObjectMapper json, ServiceTokenProvider tokens) {
        this.client = client;
        this.json = json;
        this.tokens = tokens;
    }

    @JsonIgnoreProperties(ignoreUnknown = true)
    record MoneyDto(String currency, long amountMinor) {
        static Money toDomain(MoneyDto m) {
            return m == null ? null : Money.ofMinor(m.currency(), m.amountMinor());
        }
    }

    @JsonIgnoreProperties(ignoreUnknown = true)
    record LockDto(String lockId, String accountId, MoneyDto amount, String status, Instant lockedAt, Instant unlockRequestedAt,
                   Instant unlockAt, MoneyDto balance, MoneyDto availableBalance) {
        MoneyLock toDomain() {
            return new MoneyLock(lockId, accountId, MoneyDto.toDomain(amount), status, lockedAt, unlockRequestedAt, unlockAt,
                    MoneyDto.toDomain(balance), MoneyDto.toDomain(availableBalance));
        }
    }

    @JsonIgnoreProperties(ignoreUnknown = true)
    record LockList(List<LockDto> locks) {
    }

    @Override
    public Locked lock(String tenantId, String customerId, String idempotencyKey, String accountId, Money amount) {
        return post(true, "/api/v1/money-locks", new Object[0], tenantId, customerId, idempotencyKey,
                Map.of("accountId", accountId, "amount", Map.of("currency", amount.currency().getCurrencyCode(), "amountMinor", amount.minorUnits())));
    }

    @Override
    public List<MoneyLock> list(String tenantId, String customerId) {
        try {
            return client.get().uri("/api/v1/money-locks").headers(h -> tokens.apply(h, tenantId, customerId)).retrieve()
                    .body(LockList.class).locks().stream().map(LockDto::toDomain).toList();
        } catch (RestClientResponseException e) {
            throw UpstreamErrors.of(e, json);
        } catch (ResourceAccessException e) {
            throw UpstreamErrors.unreachable(e);
        }
    }

    @JsonIgnoreProperties(ignoreUnknown = true)
    record AvailabilityDto(String accountId, MoneyDto balance, MoneyDto availableBalance) {
    }

    @JsonIgnoreProperties(ignoreUnknown = true)
    record PolicyDto(long unlockWaitHours) {
    }

    @Override
    public MoneyLock read(String tenantId, String customerId, String lockId) {
        try {
            return client.get().uri("/api/v1/money-locks/{id}", lockId).headers(h -> tokens.apply(h, tenantId, customerId)).retrieve()
                    .body(LockDto.class).toDomain();
        } catch (RestClientResponseException e) {
            throw UpstreamErrors.of(e, json);
        } catch (ResourceAccessException e) {
            throw UpstreamErrors.unreachable(e);
        }
    }

    @Override
    public MoneyLockAvailability availability(String tenantId, String customerId, String accountId) {
        try {
            AvailabilityDto a = client.get().uri(u -> u.path("/api/v1/money-locks/availability").queryParam("accountId", accountId).build())
                    .headers(h -> tokens.apply(h, tenantId, customerId)).retrieve().body(AvailabilityDto.class);
            return new MoneyLockAvailability(a.accountId(), MoneyDto.toDomain(a.balance()), MoneyDto.toDomain(a.availableBalance()));
        } catch (RestClientResponseException e) {
            throw UpstreamErrors.of(e, json);
        } catch (ResourceAccessException e) {
            throw UpstreamErrors.unreachable(e);
        }
    }

    @Override
    public long unlockWaitHours(String tenantId, String customerId) {
        try {
            return client.get().uri("/api/v1/money-locks/policy").headers(h -> tokens.apply(h, tenantId, customerId)).retrieve()
                    .body(PolicyDto.class).unlockWaitHours();
        } catch (RestClientResponseException e) {
            throw UpstreamErrors.of(e, json);
        } catch (ResourceAccessException e) {
            throw UpstreamErrors.unreachable(e);
        }
    }

    @Override
    public Locked requestUnlock(String tenantId, String customerId, String idempotencyKey, String lockId, String stepUpToken) {
        return post(false, "/api/v1/money-locks/{id}:request-unlock", new Object[] {lockId}, tenantId, customerId, idempotencyKey,
                Map.of("stepUpToken", stepUpToken));
    }

    @Override
    public Locked cancelUnlock(String tenantId, String customerId, String idempotencyKey, String lockId) {
        return post(false, "/api/v1/money-locks/{id}:cancel-unlock", new Object[] {lockId}, tenantId, customerId, idempotencyKey, null);
    }

    /** A 200 means "replay" only for the lock call (a new lock is 201); the unlock calls answer 200 and mark a replay with the header. */
    private Locked post(boolean statusMarksReplay, String path, Object[] vars, String tenantId, String customerId, String idempotencyKey,
                        Object body) {
        try {
            RestClient.RequestBodySpec spec = client.post().uri(path, vars).headers(h -> tokens.apply(h, tenantId, customerId))
                    .header("Idempotency-Key", idempotencyKey);
            ResponseEntity<LockDto> r = (body == null ? spec : spec.body(body)).retrieve().toEntity(LockDto.class);
            boolean replayed = r.getHeaders().getFirst("Idempotency-Replayed") != null || (statusMarksReplay && r.getStatusCode().value() == 200);
            return new Locked(r.getBody().toDomain(), replayed);
        } catch (RestClientResponseException e) {
            throw UpstreamErrors.of(e, json);
        } catch (ResourceAccessException e) {
            throw UpstreamErrors.unreachable(e);
        }
    }
}
