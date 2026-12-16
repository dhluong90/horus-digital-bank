package com.horus.bap.payments.application.port.out;

import com.horus.bap.payments.domain.model.PaymentAlert;
import java.util.List;

/** The customer's alerts (#320, #321). Every query carries the tenant and the customer. */
public interface AlertStore {

    /** False when an alert of this kind and source exists: the event was seen before. */
    boolean insert(PaymentAlert a);

    /** Newest first, after the cursor (an alert's createdAt and id), at most {@code limit} plus one. */
    List<PaymentAlert> page(String tenantId, String partyId, String afterCursor, int limit);
}
