package com.horus.bap.customerbff.application.port.in;

import com.horus.bap.customerbff.domain.model.AccountView;
import java.util.List;

public interface AccountsUseCase {

    List<AccountView> accounts(String tenantId, String customerId);
}
