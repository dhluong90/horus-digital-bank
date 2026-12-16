package com.horus.bap.paymentsbff.adapter.out.payments;

import com.fasterxml.jackson.annotation.JsonIgnoreProperties;
import com.horus.bap.commons.money.Money;
import com.horus.bap.commons.web.ServiceTokenProvider;
import com.horus.bap.paymentsbff.adapter.out.UpstreamErrors;
import com.horus.bap.paymentsbff.application.port.out.ScheduledPaymentsGateway;
import com.horus.bap.paymentsbff.domain.model.StandingInstruction;
import java.time.LocalDate;
import java.util.List;
import java.util.Map;
import org.springframework.web.client.ResourceAccessException;
import org.springframework.web.client.RestClient;
import org.springframework.web.client.RestClientResponseException;
import tools.jackson.databind.ObjectMapper;

/**
 * Calls payments {@code POST /api/v2/payment-orders/{id}:cancel} and {@code /api/v1/standing-instructions}. The customer id is the
 * session's and is sent as {@code partyId}; payments answers 404 for anything that is not that customer's. Codes are mapped by
 * {@link UpstreamErrors}; the payee is shown as a label only.
 */
public class RestScheduledPaymentsGateway implements ScheduledPaymentsGateway {

    private static final String PLANS = "/api/v1/standing-instructions";

    private final RestClient client;
    private final ObjectMapper json;
    private final ServiceTokenProvider tokens;

    public RestScheduledPaymentsGateway(RestClient client, ObjectMapper json, ServiceTokenProvider tokens) {
        this.client = client;
        this.json = json;
        this.tokens = tokens;
    }

    @JsonIgnoreProperties(ignoreUnknown = true)
    record MoneyDto(String currency, long amountMinor) {
    }

    @JsonIgnoreProperties(ignoreUnknown = true)
    record DebtorDto(String accountId) {
    }

    @JsonIgnoreProperties(ignoreUnknown = true)
    record RecurrenceDto(String frequency, Integer interval, Integer count, LocalDate endDate) {
    }

    @JsonIgnoreProperties(ignoreUnknown = true)
    record PlanDto(String instructionId, String status, String paymentType, DebtorDto debtorAccount, MoneyDto amount,
                   Map<String, Object> creditor, String remittance, RecurrenceDto recurrence, int nextOccurrence, LocalDate nextRun) {
        StandingInstruction toDomain() {
            Map<String, Object> c = creditor == null ? Map.of() : creditor;
            String label = StandingInstruction.labelOf(String.valueOf(c.get("kind")),
                    c.get("accountNumber") == null ? null : c.get("accountNumber").toString(),
                    c.get("billerCode") == null ? null : c.get("billerCode").toString());
            return new StandingInstruction(instructionId, status, paymentType, debtorAccount == null ? null : debtorAccount.accountId(),
                    amount == null ? null : Money.ofMinor(amount.currency(), amount.amountMinor()), label, remittance,
                    recurrence == null ? null : recurrence.frequency(), recurrence == null || recurrence.interval() == null ? 1 : recurrence.interval(),
                    recurrence == null ? null : recurrence.count(), recurrence == null ? null : recurrence.endDate(), nextOccurrence, nextRun);
        }
    }

    @JsonIgnoreProperties(ignoreUnknown = true)
    record PlanList(List<PlanDto> data) {
    }

    @Override
    public void cancel(String tenantId, String customerId, String idempotencyKey, String paymentId) {
        try {
            client.post().uri("/api/v2/payment-orders/{id}:cancel", paymentId).headers(h -> tokens.apply(h, tenantId, customerId))
                    .header("Idempotency-Key", idempotencyKey).body(Map.of("partyId", customerId)).retrieve().toBodilessEntity();
        } catch (RestClientResponseException e) {
            throw UpstreamErrors.of(e, json);
        } catch (ResourceAccessException e) {
            throw UpstreamErrors.unreachable(e);
        }
    }

    @Override
    public List<StandingInstruction> list(String tenantId, String customerId) {
        try {
            PlanList r = client.get().uri(PLANS + "?partyId={p}", customerId).headers(h -> tokens.apply(h, tenantId, customerId))
                    .retrieve().body(PlanList.class);
            return r == null || r.data() == null ? List.of() : r.data().stream().map(PlanDto::toDomain).toList();
        } catch (RestClientResponseException e) {
            throw UpstreamErrors.of(e, json);
        } catch (ResourceAccessException e) {
            throw UpstreamErrors.unreachable(e);
        }
    }

    @Override
    public StandingInstruction skip(String tenantId, String customerId, String idempotencyKey, String instructionId) {
        return act(tenantId, customerId, idempotencyKey, instructionId, "skip");
    }

    @Override
    public StandingInstruction stop(String tenantId, String customerId, String idempotencyKey, String instructionId) {
        return act(tenantId, customerId, idempotencyKey, instructionId, "stop");
    }

    private StandingInstruction act(String tenantId, String customerId, String key, String id, String action) {
        try {
            return client.post().uri(PLANS + "/{id}:" + action, id).headers(h -> tokens.apply(h, tenantId, customerId))
                    .header("Idempotency-Key", key).body(Map.of("partyId", customerId)).retrieve().body(PlanDto.class).toDomain();
        } catch (RestClientResponseException e) {
            throw UpstreamErrors.of(e, json);
        } catch (ResourceAccessException e) {
            throw UpstreamErrors.unreachable(e);
        }
    }
}
