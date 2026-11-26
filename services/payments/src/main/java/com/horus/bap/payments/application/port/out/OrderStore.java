package com.horus.bap.payments.application.port.out;

import com.horus.bap.commons.money.Money;
import com.horus.bap.payments.domain.model.PaymentOrder;
import java.time.LocalDate;
import java.util.Optional;

public interface OrderStore {

    void insert(PaymentOrder order);

    Optional<PaymentOrder> find(String tenantId, String paymentId);

    /** Locks the row so two finishing calls for one order run one after the other. */
    Optional<PaymentOrder> findForUpdate(String tenantId, String paymentId);

    void update(PaymentOrder order);

    /** Sum of the party's live (CREATED or COMPLETED) orders of the type on the business day, in the given currency. */
    Money liveTotal(String tenantId, String partyId, String paymentType, LocalDate businessDate, String currency);
}
