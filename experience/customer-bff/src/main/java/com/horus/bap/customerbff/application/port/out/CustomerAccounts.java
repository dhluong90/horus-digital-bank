package com.horus.bap.customerbff.application.port.out;

import java.util.List;

/** The customer's account list, from the account relationships of the {@code customer} service (D-098). */
public interface CustomerAccounts {

    /**
     * The core ids of the accounts linked to the customer, in the order the customer service gives them.
     *
     * @throws AccountsUnavailableException when the customer service does not answer
     */
    List<String> accountIdsOf(String tenantId, String customerId);
}
