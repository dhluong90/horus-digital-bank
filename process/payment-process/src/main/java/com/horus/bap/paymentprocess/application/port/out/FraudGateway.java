package com.horus.bap.paymentprocess.application.port.out;

import com.horus.bap.commons.money.Money;
import java.util.List;

/** The fraud adapter's payee risk assessment (#304). Throws {@link DownstreamUnavailableException} when it cannot answer. */
public interface FraudGateway {

    /** Raw 0 to 100 score, the mule-list flag and signal codes; the bank profile, not the adapter, decides what they mean (D-103). */
    record Risk(int score, boolean muleListed, List<String> signals) {
    }

    Risk assess(String tenantId, String idempotencyKey, String partyId, String accountId, String bankCode, Money amount);
}
