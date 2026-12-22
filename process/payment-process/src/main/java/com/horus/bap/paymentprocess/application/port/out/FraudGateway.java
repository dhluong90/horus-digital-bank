package com.horus.bap.paymentprocess.application.port.out;

import com.horus.bap.commons.money.Money;
import java.util.List;

/** The fraud adapter's payee risk assessment (#304). Throws {@link DownstreamUnavailableException} when it cannot answer. */
public interface FraudGateway {

    /** Raw 0 to 100 score, the mule-list flag and signal codes; the bank profile, not the adapter, decides what they mean (D-103). */
    record Risk(int score, boolean muleListed, List<String> signals) {
    }

    Risk assess(String tenantId, String idempotencyKey, String partyId, String accountId, String bankCode, Money amount);

    /**
     * Scores an overseas beneficiary (M6, #334): the payee is identified by the name the customer typed, in the beneficiary's country
     * ({@code countryCode}), at the bank named by {@code bankCode} when it is a BIC or clearing code. There is no account of this bank to look up.
     */
    default Risk assessOverseas(String tenantId, String idempotencyKey, String partyId, String beneficiaryName, String bankCode,
                                String countryCode, Money amount) {
        throw new UnsupportedOperationException("this fraud gateway does not assess an overseas beneficiary");
    }
}
