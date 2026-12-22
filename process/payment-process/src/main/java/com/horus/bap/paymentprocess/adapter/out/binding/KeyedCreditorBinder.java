package com.horus.bap.paymentprocess.adapter.out.binding;

import com.horus.bap.commons.binding.CreditorBinding;
import com.horus.bap.commons.binding.CreditorKeys;
import com.horus.bap.paymentprocess.application.port.out.CreditorBinder;
import com.horus.bap.paymentprocess.application.port.out.DownstreamUnavailableException;
import com.horus.bap.paymentprocess.domain.model.OverseasCreditor;

/** The digest under the tenant's active key. Nothing here logs the creditor or the digest. */
public class KeyedCreditorBinder implements CreditorBinder {

    private final CreditorKeys keys;

    public KeyedCreditorBinder(CreditorKeys keys) {
        this.keys = keys;
    }

    @Override
    public String bind(String tenantId, String paymentId, String paymentType, OverseasCreditor creditor) {
        var key = keys.active(tenantId).orElseThrow(() -> new DownstreamUnavailableException(
                "no binding key is held for tenant " + tenantId, null));
        try {
            return CreditorBinding.ref(key, tenantId, paymentId, paymentType, creditor.boundFields());
        } catch (CreditorBinding.Invalid e) {
            throw new IllegalStateException("the creditor cannot be bound: " + e.field(), e);
        }
    }
}
