package com.horus.bap.customerbff.application.port.out;

/** The customer service, payments or the bank's core behind it did not answer. No balance is shown, never a stale one. */
public class AccountsUnavailableException extends RuntimeException {

    public AccountsUnavailableException(String message, Throwable cause) {
        super(message, cause);
    }
}
