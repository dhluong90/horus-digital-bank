package com.horus.bap.ledger.application.port.in;

import com.horus.bap.commons.money.Money;
import com.horus.bap.ledger.domain.model.Account;
import com.horus.bap.ledger.domain.model.Journal;
import java.util.List;

public interface AccountQuery {

    record AccountView(Account account, Money balance, Money availableBalance) {
    }

    List<AccountView> accountsOf(String tenantId, String partyId);

    AccountView balanceOf(String tenantId, String partyId, String accountId);

    Account factsOf(String tenantId, String accountId);

    Journal journal(String tenantId, String journalId);
}
