package com.horus.bap.payments.application.service;

/** No name is shown: the account is unknown, closed, blocked for credit or has no name. One refusal for all of them. */
public final class OwnBankNameUnavailable extends RuntimeException {

    public OwnBankNameUnavailable() {
        super("No name can be shown for this account.", null, false, false);
    }
}
