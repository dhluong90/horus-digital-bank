package com.horus.bap.paymentprocess.domain.model;

import java.text.Normalizer;
import java.util.regex.Pattern;

/**
 * An account at another bank as the customer typed it: the account number, the bank code and the name. The name is not
 * checked with the other bank yet (#362). An account at this bank has no name until the bank read its own ({@link #unnamed}). Values are trimmed and bounded here, so nothing unbounded or with control
 * characters reaches the case, the process variables or the hub order. The limits are the ones in api/openapi.yaml
 * (ISO 20022 Max140Text for the name, Max34Text for the account, BIC length for the bank code).
 * {@link #toString()} shows the name and the account number masked only.
 */
public record ExternalCreditor(String accountNumber, String bankCode, String name) {

    public static final int ACCOUNT_NUMBER_MAX = 34;
    public static final int BANK_CODE_MAX = 11;
    public static final int NAME_MAX = 140;

    /** Letters, combining marks, digits, the space and . , ' / &amp; ( ) -; no tab, newline or other control character. */
    private static final Pattern NAME = Pattern.compile("[\\p{L}\\p{M}\\p{N} .,'/&()\\-]+");
    private static final Pattern ALPHANUMERIC = Pattern.compile("[A-Za-z0-9]+");
    /** Letters and digits in groups joined by single hyphens, as the core prints own-bank numbers (100-300001-5). */
    private static final Pattern ACCOUNT_NUMBER = Pattern.compile("[A-Za-z0-9]+(?:-[A-Za-z0-9]+)*");

    public ExternalCreditor {
        check("accountNumber", accountNumber, ACCOUNT_NUMBER_MAX, ACCOUNT_NUMBER, "letters and digits only, in groups joined by single hyphens");
        check("bankCode", bankCode, BANK_CODE_MAX, ALPHANUMERIC, "letters and digits only");
        if (name != null) {
            check("name", name, NAME_MAX, NAME, "letters, digits, spaces and . , ' / & ( ) - only");
            if (!Normalizer.isNormalized(name, Normalizer.Form.NFC)) {
                throw new Invalid("name", "name must be in Unicode normal form C");
            }
        }
    }

    /** Removes leading and trailing spaces (only U+0020, so a CR or LF is still refused), then validates. */
    public static ExternalCreditor of(String accountNumber, String bankCode, String name) {
        if (name == null || trim(name).isEmpty()) {
            throw new Invalid("name", "name is required");
        }
        return new ExternalCreditor(trim(accountNumber), trim(bankCode), trim(name));
    }

    /** An account whose holder the bank names itself (#744): the name is null until it is read, and what the request said is dropped. */
    public static ExternalCreditor unnamed(String accountNumber, String bankCode) {
        return new ExternalCreditor(trim(accountNumber), trim(bankCode), null);
    }

    /** The creditor of a plan as payments shows it. A masked name is no name: the bank reads the full one again on the day. */
    public static ExternalCreditor ofPlan(String accountNumber, String bankCode, String name) {
        return name == null || name.indexOf('*') >= 0 ? unnamed(accountNumber, bankCode) : of(accountNumber, bankCode, name);
    }

    public String maskedName() {
        return maskName(name);
    }

    public String maskedAccountNumber() {
        return maskAccountNumber(accountNumber);
    }

    /** Each word becomes its first character and three stars: "Lim Mei Ling" is "L*** M*** L***". */
    public static String maskName(String fullName) {
        if (fullName == null || fullName.isBlank()) {
            return "***";
        }
        StringBuilder sb = new StringBuilder();
        for (String word : fullName.trim().split("\\s+")) {
            if (!sb.isEmpty()) {
                sb.append(' ');
            }
            sb.appendCodePoint(word.codePointAt(0)).append("***");
        }
        return sb.toString();
    }

    /** Only the last four characters stay: "0123456789" is "***6789"; four or fewer characters show nothing. */
    public static String maskAccountNumber(String accountNumber) {
        if (accountNumber == null || accountNumber.length() <= 4) {
            return "***";
        }
        return "***" + accountNumber.substring(accountNumber.length() - 4);
    }

    @Override
    public String toString() {
        return "ExternalCreditor[accountNumber=" + maskedAccountNumber() + ", bankCode=" + bankCode + ", name=" + maskedName() + "]";
    }

    private static void check(String field, String value, int max, Pattern allowed, String charset) {
        if (value == null || value.isEmpty()) {
            throw new Invalid(field, field + " is required");
        }
        if (value.codePointCount(0, value.length()) > max) {
            throw new Invalid(field, field + " must be at most " + max + " characters");
        }
        if (!allowed.matcher(value).matches()) {
            throw new Invalid(field, field + " may contain " + charset);
        }
    }

    private static String trim(String s) {
        if (s == null) {
            return null;
        }
        int start = 0;
        int end = s.length();
        while (start < end && s.charAt(start) == ' ') {
            start++;
        }
        while (end > start && s.charAt(end - 1) == ' ') {
            end--;
        }
        return s.substring(start, end);
    }

    /** A typed value that is missing, too long or has a character outside the allow-list. The message never echoes it. */
    public static final class Invalid extends IllegalArgumentException {
        private final String field;

        Invalid(String field, String message) {
            super(message);
            this.field = field;
        }

        public String field() {
            return field;
        }
    }
}
