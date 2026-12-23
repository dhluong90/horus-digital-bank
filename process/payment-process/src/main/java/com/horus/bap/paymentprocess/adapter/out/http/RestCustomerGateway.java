package com.horus.bap.paymentprocess.adapter.out.http;

import com.horus.bap.commons.web.ServiceTokenProvider;
import com.horus.bap.paymentprocess.adapter.out.http.HttpSupport.MoneyDto;
import com.horus.bap.paymentprocess.application.port.out.CustomerGateway;
import com.horus.bap.paymentprocess.application.port.out.DownstreamUnavailableException;
import java.util.Optional;
import org.springframework.web.client.HttpClientErrorException;
import org.springframework.web.client.RestClient;
import org.springframework.web.client.RestClientException;

/** REST client for {@code services/customer}, sending the service token and instance {@code X-Tenant-Id}. */
public class RestCustomerGateway implements CustomerGateway {

    private final RestClient http;
    private final ServiceTokenProvider tokens;

    public RestCustomerGateway(RestClient.Builder builder, DownstreamProperties props, ServiceTokenProvider tokens) {
        this.http = HttpSupport.client(builder, props.customerUrl(), props);
        this.tokens = tokens;
    }

    @Override
    public Optional<PartyFacts> partyFacts(String tenantId, String partyId) {
        try {
            PartyFactsDto dto = http.get()
                    .uri("/api/v1/parties/{partyId}/payment-facts", partyId)
                    .headers(h -> HttpSupport.headers(h, tokens, tenantId, null, null))
                    .retrieve()
                    .body(PartyFactsDto.class);
            if (dto == null) {
                return Optional.empty();
            }
            return Optional.of(new PartyFacts(
                    dto.partyId(), dto.fullName(), dto.status(), dto.kycState(),
                    dto.segment(), dto.restricted(), dto.channel()));
        } catch (HttpClientErrorException.NotFound e) {
            return Optional.empty();
        } catch (RestClientException e) {
            throw new DownstreamUnavailableException("customer party facts unavailable: " + e.getMessage(), e);
        }
    }

    @Override
    public Optional<PayeeFacts> payeeFacts(String tenantId, String partyId, String payeeId) {
        try {
            PayeeFactsDto dto = http.get()
                    .uri("/api/v1/payees/{payeeId}/facts", payeeId)
                    .headers(h -> HttpSupport.headers(h, tokens, tenantId, partyId, null))
                    .retrieve()
                    .body(PayeeFactsDto.class);
            if (dto == null) {
                return Optional.empty();
            }
            // A record without the flag is read as new: only an explicit false lowers the step-up.
            return Optional.of(new PayeeFacts(dto.payeeId(), dto.partyId(), !Boolean.FALSE.equals(dto.newPayee())));
        } catch (HttpClientErrorException.NotFound e) {
            return Optional.empty();
        } catch (RestClientException e) {
            throw new DownstreamUnavailableException("customer payee facts unavailable: " + e.getMessage(), e);
        }
    }

    @Override
    public AccountRelationship accountRelationship(String tenantId, String partyId, String accountId) {
        try {
            AccountRelationshipDto dto = http.get()
                    .uri("/api/v1/parties/{partyId}/account-relationships/{accountId}", partyId, accountId)
                    .headers(h -> HttpSupport.headers(h, tokens, tenantId, null, null))
                    .retrieve()
                    .body(AccountRelationshipDto.class);
            if (dto == null) {
                return new AccountRelationship(partyId, accountId, false, "NONE", "NONE", false);
            }
            return new AccountRelationship(
                    dto.partyId(), dto.accountId(), dto.linked(),
                    dto.relationshipType(), dto.mandateType(), dto.canDebit());
        } catch (HttpClientErrorException.NotFound e) {
            return new AccountRelationship(partyId, accountId, false, "NONE", "NONE", false);
        } catch (RestClientException e) {
            throw new DownstreamUnavailableException("customer account relationship unavailable: " + e.getMessage(), e);
        }
    }

    @Override
    public SentAlert sendAlert(String tenantId, String key, AlertCommand command) {
        try {
            AlertDto reply = http.post()
                    .uri("/api/v1/alerts")
                    .headers(h -> HttpSupport.headers(h, tokens, tenantId, null, key))
                    .body(new AlertBody(
                            command.partyId(),
                            command.channel(),
                            command.event(),
                            command.template(),
                            command.message(),
                            MoneyDto.of(command.amount()),
                            command.payeeNameMasked(),
                            command.reference()))
                    .retrieve()
                    .body(AlertDto.class);
            if (reply == null) {
                return new SentAlert("", "SENT");
            }
            return new SentAlert(reply.alertId(), reply.status());
        } catch (HttpClientErrorException e) {
            int status = e.getStatusCode().value();
            if (status == 408 || status == 429) {
                throw new DownstreamUnavailableException("customer alert send throttled: " + status, e);
            }
            throw new com.horus.bap.paymentprocess.application.port.out.DownstreamRejectedException("customer refused the alert: " + status, e);
        } catch (RestClientException e) {
            throw new DownstreamUnavailableException("customer alert send failed: " + e.getMessage(), e);
        }
    }

    private record PartyFactsDto(String partyId, String fullName, String status, String kycState,
                                String segment, boolean restricted, String channel) {
    }

    @com.fasterxml.jackson.annotation.JsonIgnoreProperties(ignoreUnknown = true)
    private record PayeeFactsDto(String payeeId, String partyId, Boolean newPayee) {
    }

    private record AccountRelationshipDto(String partyId, String accountId, boolean linked,
                                          String relationshipType, String mandateType, boolean canDebit) {
    }

    private record AlertBody(String partyId, String channel, String event, String template, String message,
                             MoneyDto amount, String payeeNameMasked, String reference) {
    }

    private record AlertDto(String alertId, String status) {
    }
}
