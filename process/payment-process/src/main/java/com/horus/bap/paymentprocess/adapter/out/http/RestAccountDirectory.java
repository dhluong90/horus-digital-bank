package com.horus.bap.paymentprocess.adapter.out.http;

import com.horus.bap.commons.web.ServiceTokenProvider;
import com.horus.bap.paymentprocess.application.port.out.AccountDirectory;
import java.util.List;
import org.springframework.web.client.RestClient;

/** Reads the customer's accounts from the ledger with this service's own token, naming the customer in a verified header. */
public class RestAccountDirectory implements AccountDirectory {

    private final RestClient client;
    private final ServiceTokenProvider tokens;

    public RestAccountDirectory(RestClient.Builder builder, DownstreamProperties props, ServiceTokenProvider tokens) {
        this.client = HttpSupport.client(builder, props.ledgerUrl(), props);
        this.tokens = tokens;
    }

    record Account(String accountId, String currency) {
    }

    record AccountList(List<Account> data) {
    }

    @Override
    public List<OwnedAccount> accountsOf(String tenantId, String customerId) {
        AccountList list = HttpSupport.call("ledger", () -> client.get().uri("/api/v1/accounts")
                .headers(h -> HttpSupport.headers(h, tokens, tenantId, customerId, null)).retrieve().body(AccountList.class));
        return list == null || list.data() == null ? List.of()
                : list.data().stream().map(a -> new OwnedAccount(a.accountId(), a.currency())).toList();
    }
}
