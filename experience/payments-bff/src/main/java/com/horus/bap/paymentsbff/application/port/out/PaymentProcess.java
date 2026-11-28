package com.horus.bap.paymentsbff.application.port.out;

import com.horus.bap.commons.money.Money;
import com.horus.bap.paymentsbff.domain.model.PaymentStatus;
import java.util.Optional;

/** The payment-process service one layer below. It is called with this service's own token and the customer named in a verified header; the customer's token is never forwarded (#48). */
public interface PaymentProcess {

    Started start(String tenantId, String customerId, String idempotencyKey, Start command);

    Optional<PaymentStatus> find(String tenantId, String customerId, String paymentId);

    record Start(String type, String fromAccountId, String toAccountId, Money amount, String reference) {
    }

    record Started(String paymentId, PaymentStatus.State status, boolean replay) {
    }

    /** payment-process refused the call; the code is its problem code, mapped to a channel code by the adapter. */
    class Refused extends RuntimeException {
        private final int status;
        private final String code;

        public Refused(int status, String code, String detail) {
            super(detail);
            this.status = status;
            this.code = code;
        }

        public int status() {
            return status;
        }

        public String code() {
            return code;
        }
    }

    class Unavailable extends RuntimeException {
        public Unavailable(String message, Throwable cause) {
            super(message, cause);
        }
    }
}
