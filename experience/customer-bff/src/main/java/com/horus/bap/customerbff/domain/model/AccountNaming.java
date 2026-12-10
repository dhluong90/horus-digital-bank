package com.horus.bap.customerbff.domain.model;

import java.util.Map;
import java.util.Objects;

/**
 * How an account is named on screen without a store of its own: the name comes from the core product code and the masked
 * number from the core account id. Both are bank settings.
 *
 * @param productNames     core product code to the name the customer sees, for example EVERYDAY to Everyday
 * @param maskedDigits     how many trailing digits of the account number are shown
 * @param checkDigitSuffix true when the last hyphen-separated part of the id is a check digit that is not shown
 */
public record AccountNaming(Map<String, String> productNames, int maskedDigits, boolean checkDigitSuffix) {

    public AccountNaming {
        productNames = Map.copyOf(Objects.requireNonNull(productNames, "productNames"));
        if (maskedDigits < 1) {
            throw new IllegalArgumentException("maskedDigits must be at least 1");
        }
    }

    /** The configured name of the product; the product code itself when none is configured; the masked number when the core names no product. */
    public String nameOf(String productCode, String accountId) {
        if (productCode == null || productCode.isBlank()) {
            return maskedNumber(accountId);
        }
        return productNames.getOrDefault(productCode, productCode);
    }

    /** The trailing digits of the account number, for example 0001 for 100-200001-1 with a check digit suffix. */
    public String maskedNumber(String accountId) {
        String number = accountId;
        int last = accountId.lastIndexOf('-');
        if (checkDigitSuffix && last > 0) {
            number = accountId.substring(0, last);
        }
        String digits = number.replaceAll("[^0-9]", "");
        return digits.length() <= maskedDigits ? digits : digits.substring(digits.length() - maskedDigits);
    }
}
