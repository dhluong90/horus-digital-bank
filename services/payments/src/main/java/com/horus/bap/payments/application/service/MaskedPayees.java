package com.horus.bap.payments.application.service;

import com.horus.bap.payments.application.port.out.OrderV2Store;
import com.horus.bap.payments.domain.model.HolderNameMask;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/**
 * Who was paid, as a person may read it (#723): the name a payment keeps, whatever its kind, masked by {@link HolderNameMask}. Every reader
 * that shows or tells a payee asks here and not the order's own columns, so no kind of payment loses its name and none leaves in full.
 */
public class MaskedPayees {

    private final OrderV2Store orders;

    public MaskedPayees(OrderV2Store orders) {
        this.orders = orders;
    }

    /** The masked payee by payment id, in one query. A payment without a name, or with only white space, is left out. */
    public Map<String, String> of(String tenantId, List<String> paymentIds) {
        Map<String, String> masked = new LinkedHashMap<>();
        orders.payeeNames(tenantId, paymentIds).forEach((id, name) -> {
            String m = HolderNameMask.mask(name);
            if (m != null && !m.isBlank()) {
                masked.put(id, m);
            }
        });
        return masked;
    }

    /** The masked payee of one payment, or null when it has no name. */
    public String of(String tenantId, String paymentId) {
        return of(tenantId, List.of(paymentId)).get(paymentId);
    }
}
