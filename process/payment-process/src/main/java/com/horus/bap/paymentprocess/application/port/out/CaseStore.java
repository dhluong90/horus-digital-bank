package com.horus.bap.paymentprocess.application.port.out;

import com.horus.bap.paymentprocess.domain.model.PaymentCase;
import com.horus.bap.commons.money.Money;
import java.time.Instant;
import java.util.Collection;
import java.util.Optional;

public interface CaseStore {

    void insert(PaymentCase paymentCase);

    Optional<PaymentCase> find(String tenantId, String paymentId);

    /** Writes the status, reason, limit decision, hold, journal and completion time of the case. */
    void update(PaymentCase paymentCase);

    /** The customer changed the amount while the payment waited for its day (#740): the open case shows and counts the new one. */
    void changeAmount(String tenantId, String paymentId, Money amount);

    void setInstanceId(String tenantId, String paymentId, String instanceId);

    /**
     * What the customer has sent or has pending in {@code currency} since {@code since}, without the case {@code excludePaymentId} and
     * without the {@code exemptTypes} (payments to the customer's own accounts). Rejected cases do not count. Another case that is
     * written at the same moment counts too, so two payments started together cannot both slip under a total (#302).
     */
    Money liveTotalSince(String tenantId, String customerId, String currency, Instant since, Collection<String> exemptTypes,
                         String excludePaymentId);

    /**
     * How many payments the customer started since {@code since}, whatever became of them, without the case {@code excludePaymentId} and
     * without the {@code exemptTypes}. The velocity signal of the scam rules (#304).
     */
    int countSince(String tenantId, String customerId, Instant since, Collection<String> exemptTypes, String excludePaymentId);
}
