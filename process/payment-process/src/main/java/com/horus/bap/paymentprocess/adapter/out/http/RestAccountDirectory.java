package com.horus.bap.paymentprocess.adapter.out.http;

import com.horus.bap.paymentprocess.application.port.out.AccountDirectory;
import java.util.List;
import org.springframework.web.client.RestClient;

public class RestAccountDirectory implements AccountDirectory {

    private final RestClient client;

    public RestAccountDirectory(RestClient.Builder builder, DownstreamProperties props) {
        this.client = HttpSupport.client(builder, props.ledgerUrl(), props);
    }

    record Account(String accountId, String currency) {
    }

    record AccountList(List<Account> data) {
    }

    @Override
    public List<OwnedAccount> accountsOf(String customerToken) {
        AccountList list = HttpSupport.call("ledger", () -> client.get().uri("/api/v1/accounts")
                .headers(h -> h.setBearerAuth(customerToken)).retrieve().body(AccountList.class));
        return list == null || list.data() == null ? List.of()
                : list.data().stream().map(a -> new OwnedAccount(a.accountId(), a.currency())).toList();
    }
}
