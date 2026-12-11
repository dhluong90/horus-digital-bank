package com.horus.bap.paymentsbff.domain.model;

/**
 * The holder's name of a payable Harbour Bank account, shown to the customer before paying. Personal data: {@code toString}
 * leaves the name out so it cannot reach a log line.
 */
public record OwnBankName(String accountNumber, String holderName) {

    @Override
    public String toString() {
        return "OwnBankName[accountNumber=" + accountNumber + "]";
    }
}
