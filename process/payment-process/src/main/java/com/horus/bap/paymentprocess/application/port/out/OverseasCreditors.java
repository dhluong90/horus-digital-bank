package com.horus.bap.paymentprocess.application.port.out;

import com.horus.bap.paymentprocess.domain.model.OverseasCreditor;
import java.util.Optional;

/**
 * The overseas beneficiary of a payment in flight (M6, #334). It is personal data: it stays sealed in the case and is read where it is
 * sent to payments, so the process variables and the logs never hold it.
 */
public interface OverseasCreditors {

    /** The text the case keeps (and the case store seals) for this creditor. */
    String write(OverseasCreditor creditor);

    /** The creditor of an open case; empty for any other payment and once the case has ended. */
    Optional<OverseasCreditor> find(String tenantId, String paymentId);

    /** No overseas creditor is held: for a process that pays none. */
    static OverseasCreditors none() {
        return new OverseasCreditors() {
            @Override
            public String write(OverseasCreditor creditor) {
                throw new UnsupportedOperationException("no overseas creditors are held");
            }

            @Override
            public Optional<OverseasCreditor> find(String tenantId, String paymentId) {
                return Optional.empty();
            }
        };
    }
}
