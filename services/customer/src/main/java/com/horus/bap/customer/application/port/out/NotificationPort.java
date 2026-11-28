package com.horus.bap.customer.application.port.out;

import com.horus.bap.commons.money.Money;
import java.time.Instant;

/** Outbound notification adapter port (/notify/v1, W50 / W51). */
public interface NotificationPort {

    /** Idempotent on {@code key}. */
    NotificationReceipt send(String key, NotificationCommand command);

    record NotificationCommand(String partyId, String channel, String event, String template, String message,
                               Money amount, String payeeNameMasked, String reference) {
    }

    record NotificationReceipt(String notificationId, String status, Instant sentAt) {
    }

    class NotifyUnavailableException extends RuntimeException {
        public NotifyUnavailableException(String message, Throwable cause) {
            super(message, cause);
        }
    }

    class NotifyRejectedException extends RuntimeException {
        private final String code;

        public NotifyRejectedException(String code, String message) {
            super(message);
            this.code = code;
        }

        public String code() {
            return code;
        }
    }
}
