package com.horus.bap.paymentsbff.adapter.out.paymentprocess;

import com.fasterxml.jackson.annotation.JsonIgnoreProperties;
import com.horus.bap.commons.money.Money;
import com.horus.bap.commons.web.ServiceTokenProvider;
import com.horus.bap.paymentsbff.application.port.out.PaymentProcess;
import com.horus.bap.paymentsbff.domain.model.PaymentStatus;
import com.horus.bap.paymentsbff.domain.model.PaymentStatus.State;
import java.time.Instant;
import java.util.Map;
import java.util.Optional;
import org.springframework.http.HttpHeaders;
import org.springframework.http.HttpStatusCode;
import org.springframework.web.client.ResourceAccessException;
import org.springframework.web.client.RestClient;
import org.springframework.web.client.RestClientResponseException;
import tools.jackson.databind.ObjectMapper;

/** Calls payment-process with this service's token and the customer in a verified header. Its codes are mapped to the channel's codes; no retry (T-08). */
public class RestPaymentProcess implements PaymentProcess {

    private static final String OWN = "OWN_TRANSFER";
    private static final String OTHER_BANK = "SG_FAST_ACCOUNT";

    private final RestClient client;
    private final ObjectMapper json;
    private final ServiceTokenProvider tokens;

    public RestPaymentProcess(RestClient client, ObjectMapper json, ServiceTokenProvider tokens) {
        this.client = client;
        this.json = json;
        this.tokens = tokens;
    }

    record MoneyDto(String currency, long amountMinor) {
    }

    record Remittance(String unstructured) {
    }

    record CreditorDto(String accountNumber, String bankCode, String name) {
    }

    @com.fasterxml.jackson.annotation.JsonInclude(com.fasterxml.jackson.annotation.JsonInclude.Include.NON_NULL)
    record Command(String paymentType, String debtorAccountId, String creditorAccountId, CreditorDto creditorAccount,
                   MoneyDto instructedAmount, Remittance remittanceInformation, String endToEndId, String payeeId) {
    }

    @JsonIgnoreProperties(ignoreUnknown = true)
    record Accepted(String paymentId, String status) {
    }

    @JsonIgnoreProperties(ignoreUnknown = true)
    record Case(String paymentId, String status, String debtorAccountId, String creditorAccountId, CreditorDto creditorAccount,
                MoneyDto instructedAmount, Remittance remittanceInformation, String reasonCode, String reasonMessage, LimitDto limit, Instant createdAt, Instant completedAt) {
    }

    @JsonIgnoreProperties(ignoreUnknown = true)
    record LimitDto(MoneyDto daily, MoneyDto usedToday, MoneyDto remaining, Instant resetsAt) {
        PaymentStatus.LimitDetail toDomain() {
            return new PaymentStatus.LimitDetail(money(daily), money(usedToday), money(remaining), resetsAt);
        }

        private static Money money(MoneyDto m) {
            return Money.ofMinor(m.currency(), m.amountMinor());
        }
    }

    @Override
    public Started start(String tenantId, String customerId, String idempotencyKey, Start c) {
        boolean own = OWN.equals(c.type());
        if (!own && !OTHER_BANK.equals(c.type())) {
            throw new Refused(422, "PAYMENT_TYPE_UNSUPPORTED", "This payment type is not supported.");
        }
        CreditorDto other = own ? null : new CreditorDto(c.creditor().accountNumber(), c.creditor().bankCode(), c.creditor().name());
        Command body = new Command(own ? "INTERNAL_TRANSFER" : OTHER_BANK, c.fromAccountId(), own ? c.toAccountId() : null, other,
                new MoneyDto(c.amount().currency().getCurrencyCode(), c.amount().minorUnits()),
                c.reference() == null || c.reference().isBlank() ? null : new Remittance(c.reference()), null, c.payeeId());
        try {
            var response = client.post().uri("/process/v1/payments").headers(h -> tokens.apply(h, tenantId, customerId))
                    .header("Idempotency-Key", idempotencyKey).body(body).retrieve().toEntity(Accepted.class);
            Accepted a = response.getBody();
            boolean replay = "true".equals(response.getHeaders().getFirst("Idempotency-Replayed"));
            return new Started(a.paymentId(), state(a.status()), replay);
        } catch (RestClientResponseException e) {
            throw refused(e);
        } catch (ResourceAccessException e) {
            throw new Unavailable("payment-process unreachable", e);
        }
    }

    @Override
    public Optional<PaymentStatus> find(String tenantId, String customerId, String paymentId) {
        try {
            Case c = client.get().uri("/process/v1/payments/{id}", paymentId).headers(h -> tokens.apply(h, tenantId, customerId))
                    .retrieve().body(Case.class);
            return Optional.of(new PaymentStatus(c.paymentId(), state(c.status()), c.creditorAccount() == null ? OWN : OTHER_BANK, c.debtorAccountId(), c.creditorAccountId(),
                    Money.ofMinor(c.instructedAmount().currency(), c.instructedAmount().amountMinor()),
                    c.remittanceInformation() == null ? null : c.remittanceInformation().unstructured(), c.reasonCode(), c.reasonMessage(),
                    c.limit() == null ? null : c.limit().toDomain(), c.createdAt(), c.completedAt()));
        } catch (RestClientResponseException e) {
            if (e.getStatusCode().value() == 404) {
                return Optional.empty();
            }
            throw refused(e);
        } catch (ResourceAccessException e) {
            throw new Unavailable("payment-process unreachable", e);
        }
    }

    @JsonIgnoreProperties(ignoreUnknown = true)
    record StoredCreditorDto(String accountNumber, String bankCode) {
    }

    @Override
    public Optional<StoredCreditor> findCreditor(String tenantId, String customerId, String paymentId) {
        try {
            StoredCreditorDto c = client.get().uri("/process/v1/payments/{id}/creditor", paymentId)
                    .headers(h -> tokens.apply(h, tenantId, customerId)).retrieve().body(StoredCreditorDto.class);
            return Optional.of(new StoredCreditor(c.accountNumber(), c.bankCode()));
        } catch (RestClientResponseException e) {
            if (e.getStatusCode().value() == 404) {
                return Optional.empty();
            }
            throw refused(e);
        } catch (ResourceAccessException e) {
            throw new Unavailable("payment-process unreachable", e);
        }
    }

    record StepUpBody(String stepUpToken) {
    }

    @Override
    public void sendStepUpToken(String tenantId, String customerId, String idempotencyKey, String paymentId, String stepUpToken) {
        try {
            client.post().uri("/process/v1/payments/{id}/step-up", paymentId).headers(h -> tokens.apply(h, tenantId, customerId))
                    .header("Idempotency-Key", idempotencyKey).body(new StepUpBody(stepUpToken)).retrieve().toBodilessEntity();
        } catch (RestClientResponseException e) {
            // 503 STEP_UP_UNAVAILABLE keeps its code (nothing was handed over, the same key may be repeated); other 5xx is plain unavailable.
            if (e.getStatusCode().value() == 503 && "STEP_UP_UNAVAILABLE".equals(problemCode(e))) {
                throw new Refused(503, "STEP_UP_UNAVAILABLE", "We cannot confirm it's you right now. Nothing was sent; try again shortly.", 5);
            }
            throw refused(e);
        } catch (ResourceAccessException e) {
            throw new Unavailable("payment-process unreachable", e);
        }
    }

    private String problemCode(RestClientResponseException e) {
        try {
            Object code = json.readValue(e.getResponseBodyAsByteArray(), Map.class).get("code");
            return code == null ? null : String.valueOf(code);
        } catch (RuntimeException ignored) {
            return null;
        }
    }

    /** The case status CREATED or PENDING shows as PENDING; the channel has three states only. */
    static State state(String s) {
        return switch (s) {
            case "COMPLETED" -> State.COMPLETED;
            case "REJECTED" -> State.REJECTED;
            default -> State.PENDING;
        };
    }

    private RuntimeException refused(RestClientResponseException e) {
        HttpStatusCode status = e.getStatusCode();
        if (status.is5xxServerError()) {
            return new Unavailable("payment-process answered " + status.value(), e);
        }
        String code = "SERVICE_UNAVAILABLE";
        String detail = e.getMessage();
        try {
            Map<?, ?> problem = json.readValue(e.getResponseBodyAsByteArray(), Map.class);
            if (problem.get("code") != null) {
                code = String.valueOf(problem.get("code"));
            }
            if (problem.get("detail") != null) {
                detail = String.valueOf(problem.get("detail"));
            }
        } catch (RuntimeException ignored) {
            // keep the defaults
        }
        if ("PAYMENT_TYPE_INACTIVE".equals(code)) {
            code = "PAYMENT_TYPE_UNSUPPORTED";
        }
        return new Refused(status.value(), code, detail);
    }
}
