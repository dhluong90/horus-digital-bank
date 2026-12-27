package com.horus.bap.paymentprocess.config;

import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.NotEmpty;
import java.util.List;
import org.springframework.boot.context.properties.ConfigurationProperties;
import org.springframework.validation.annotation.Validated;

/**
 * This bank, as a payment names it (#744).
 *
 * @param bankCodes the bank codes of this bank, the main one first, the same as {@code payments.proxy-lookup.on-us-bank-codes}: the holder's name of an account
 *                  under one of them comes from the bank's own name check, never from the request
 */
@Validated
@ConfigurationProperties("payment-process.own-bank")
public record OwnBankProperties(@NotEmpty List<@NotBlank String> bankCodes) {

    /** The code shown for an account the bank itself holds. */
    public String mainCode() {
        return bankCodes.getFirst();
    }
}
