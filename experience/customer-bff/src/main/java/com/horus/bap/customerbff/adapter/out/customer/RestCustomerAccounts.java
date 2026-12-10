package com.horus.bap.customerbff.adapter.out.customer;

import com.horus.bap.commons.web.ServiceTokenProvider;
import com.horus.bap.customerbff.application.port.out.AccountsUnavailableException;
import com.horus.bap.customerbff.application.port.out.CustomerAccounts;
import java.util.List;
import org.springframework.web.client.ResourceAccessException;
import org.springframework.web.client.RestClient;
import org.springframework.web.client.RestClientResponseException;

/** {@code GET /api/v1/parties/{partyId}/account-relationships} of {@code customer}, with this service's token (#48). */
public class RestCustomerAccounts implements CustomerAccounts {

    private final RestClient client;
    private final ServiceTokenProvider tokens;

    public RestCustomerAccounts(RestClient client, ServiceTokenProvider tokens) {
        this.client = client;
        this.tokens = tokens;
    }

    record RelationshipDto(String accountId, boolean linked) {
    }

    record RelationshipList(List<RelationshipDto> data) {
    }

    @Override
    public List<String> accountIdsOf(String tenantId, String customerId) {
        try {
            RelationshipList list = client.get().uri("/api/v1/parties/{partyId}/account-relationships", customerId)
                    .headers(h -> tokens.apply(h, tenantId, customerId)).retrieve().body(RelationshipList.class);
            return list == null || list.data() == null ? List.of()
                    : list.data().stream().filter(RelationshipDto::linked).map(RelationshipDto::accountId).toList();
        } catch (ResourceAccessException e) {
            throw new AccountsUnavailableException("customer did not answer", e);
        } catch (RestClientResponseException e) {
            if (e.getStatusCode().is5xxServerError()) {
                throw new AccountsUnavailableException("customer answered " + e.getStatusCode().value(), e);
            }
            throw e;
        }
    }
}
