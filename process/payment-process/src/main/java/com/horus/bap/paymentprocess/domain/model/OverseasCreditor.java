package com.horus.bap.paymentprocess.domain.model;

import com.horus.bap.commons.binding.CreditorBinding;
import com.horus.bap.commons.money.Money;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.regex.Pattern;

/**
 * An overseas beneficiary as the customer typed it, with the firm quote the customer confirmed (M6, #334, #335). The process does not
 * judge the corridor, the purposes or the fields a route needs: payments does, from the bank profile, when the order is created. What
 * this type does is bound every value (so nothing unbounded or with control characters reaches the case, the screening or the hub order),
 * keep the three things screening must read (beneficiary name, bank, country) in one place, and print masked only.
 *
 * <p>The beneficiary and bank maps pass through to payments as they are, one level of nesting at most, so a field the profile adds
 * for a corridor needs no change here. (Since the digest, every field must be one {@link CreditorBinding} knows: an unknown field is a 422,
 * and every text is made NFC with the spaces at both ends removed before anything else looks at it. What is stored, sent to payments
 * and the hub, and hashed is that one form.)
 *
 * <p>{@code creditorRef} is the keyed digest the step-up is bound to ({@code OVERSEAS1:<kid>:<hex>}), set once at accept by
 * {@link #withCreditorRef}. It is never shown to the app.
 */
public record OverseasCreditor(String country, Map<String, Object> beneficiary, Map<String, Object> bank, String quoteId,
                               Money creditAmount, String chargeBearer, String purposeCode, String creditorRef) {

    public static final int NAME_MAX = 140;
    public static final int VALUE_MAX = 140;
    public static final int PROXY_VALUE_MAX = 128;
    public static final int QUOTE_ID_MAX = 64;
    private static final int MAP_ENTRIES_MAX = 16;

    private static final Pattern COUNTRY = Pattern.compile("[A-Z]{2}");
    private static final Pattern NAME = Pattern.compile("[\\p{L}\\p{M}\\p{N} .,'/&()\\-]+");
    private static final Pattern KEY = Pattern.compile("[A-Za-z][A-Za-z0-9]{0,29}");
    private static final Pattern QUOTE_ID = Pattern.compile("[A-Za-z0-9._:\\-]+");
    private static final Pattern PURPOSE = Pattern.compile("[A-Z]{4}");
    private static final Pattern BEARER = Pattern.compile("[A-Z]{2,4}");
    private static final Pattern ACCOUNT = Pattern.compile("[A-Za-z0-9]+(?:-[A-Za-z0-9]+)*");
    private static final Pattern IBAN = Pattern.compile("[A-Z]{2}[0-9]{2}[A-Z0-9]{1,30}");
    private static final Pattern METHOD = Pattern.compile("[A-Z][A-Z0-9_]{0,39}");
    private static final Pattern CODE = Pattern.compile("[A-Za-z0-9]+");
    private static final List<String> NESTED = List.of("address", "proxy");

    public OverseasCreditor {
        country = require("country", country, 2, COUNTRY, "an ISO 3166 alpha-2 code in capitals");
        beneficiary = map("beneficiary", beneficiary, true, 1);
        bank = map("bank", bank, false, 1);
        String name = text(beneficiary, "name");
        if (name != null) {
            checkName("beneficiary.name", name);
        } else if (creditorRef != null || lookupIdOf(beneficiary) == null) {
            throw new Invalid("beneficiary.name", "beneficiary.name is required");
        }
        if (bank.get("name") instanceof String bankName) {
            checkName("bank.name", bankName);
        }
        checkIdentifiers(beneficiary, bank);
        quoteId = require("quoteId", quoteId, QUOTE_ID_MAX, QUOTE_ID, "letters, digits and . _ : - only");
        if (creditAmount == null || creditAmount.isNegative() || creditAmount.isZero()) {
            throw new Invalid("creditAmount", "creditAmount must be greater than zero: what the beneficiary receives");
        }
        chargeBearer = optional("chargeBearer", chargeBearer, 4, BEARER, "two to four capital letters");
        purposeCode = optional("purposeCode", purposeCode, 4, PURPOSE, "four capital letters");
        if (creditorRef != null && CreditorBinding.kidOf(creditorRef).isEmpty()) {
            throw new Invalid("creditorRef", "creditorRef is not a version 1 reference");
        }
        try {
            // The shape the digest can bind: an unknown field or a text not in stored form is refused here, not when the digest is made.
            CreditorBinding.check(boundFields(country, beneficiary, bank, quoteId, creditAmount, chargeBearer, purposeCode));
        } catch (CreditorBinding.Invalid e) {
            String field = e.field().startsWith("creditor.") ? e.field().substring("creditor.".length()) : e.field();
            throw new Invalid(field, field + " is not allowed or not in the form that is stored");
        }
    }

    /** The creditor without a digest. */
    public OverseasCreditor(String country, Map<String, Object> beneficiary, Map<String, Object> bank, String quoteId, Money creditAmount,
                            String chargeBearer, String purposeCode) {
        this(country, beneficiary, bank, quoteId, creditAmount, chargeBearer, purposeCode, null);
    }

    /** The same creditor with the digest it was bound to at accept. */
    public OverseasCreditor withCreditorRef(String ref) {
        return new OverseasCreditor(country, beneficiary, bank, quoteId, creditAmount, chargeBearer, purposeCode, ref);
    }

    /** The same creditor with the full name the bank's name check answered; before it is bound. */
    public OverseasCreditor withBeneficiaryName(String name) {
        Map<String, Object> b = new LinkedHashMap<>(beneficiary);
        b.put("name", name);
        return new OverseasCreditor(country, b, bank, quoteId, creditAmount, chargeBearer, purposeCode, creditorRef);
    }

    /** The name check of a PayNow link, or null for a beneficiary with an account. */
    public String proxyLookupId() {
        return lookupIdOf(beneficiary);
    }

    /** The PayNow link itself; never printed. */
    public String proxyValue() {
        return beneficiary.get("proxy") instanceof Map<?, ?> p && p.get("value") instanceof String v ? v : null;
    }

    private static String lookupIdOf(Map<String, Object> beneficiary) {
        return beneficiary != null && beneficiary.get("proxy") instanceof Map<?, ?> p && p.get("proxyLookupId") instanceof String id && !id.isBlank()
                ? id.trim() : null;
    }

    /** What the digest covers, as {@link CreditorBinding} reads it. */
    public Map<String, Object> boundFields() {
        return boundFields(country, beneficiary, bank, quoteId, creditAmount, chargeBearer, purposeCode);
    }

    private static Map<String, Object> boundFields(String country, Map<String, Object> beneficiary, Map<String, Object> bank, String quoteId,
                                                   Money creditAmount, String chargeBearer, String purposeCode) {
        Map<String, Object> out = new LinkedHashMap<>();
        out.put("country", country);
        out.put("beneficiary", beneficiary);
        if (!bank.isEmpty()) {
            out.put("bank", bank);
        }
        out.put("quoteId", quoteId);
        out.put("creditAmount", Map.of("currency", creditAmount.currency().getCurrencyCode(), "amountMinor", creditAmount.minorUnits()));
        if (chargeBearer != null) {
            out.put("chargeBearer", chargeBearer);
        }
        if (purposeCode != null) {
            out.put("purposeCode", purposeCode);
        }
        return out;
    }

    /** The values of the fields as typed, trimmed of spaces; a blank optional value is absent. */
    public static OverseasCreditor of(String country, Map<String, Object> beneficiary, Map<String, Object> bank, String quoteId,
                                      Money creditAmount, String chargeBearer, String purposeCode, String proxyLookupId) {
        Map<String, Object> b = beneficiary == null ? null : new LinkedHashMap<>(beneficiary);
        if (proxyLookupId != null && !proxyLookupId.isBlank() && b != null && b.get("proxy") instanceof Map<?, ?> p) {
            Map<String, Object> proxy = new LinkedHashMap<>();
            p.forEach((k, v) -> proxy.put(String.valueOf(k), v));
            proxy.putIfAbsent("proxyLookupId", proxyLookupId);
            b.put("proxy", proxy);
        }
        if (lookupIdOf(b) != null) {
            b.remove("name"); // the name check has the name; the customer only saw it masked, so what the request says is dropped (#744)
        }
        return new OverseasCreditor(trim("country", country), b, bank, trim("quoteId", quoteId), creditAmount, trim("chargeBearer", chargeBearer),
                trim("purposeCode", purposeCode), null);
    }

    /** What screening reads first: the name of the person or company that is paid. */
    public String beneficiaryName() {
        return text(beneficiary, "name");
    }

    /** What screening reads about the bank: its name, else its BIC, else its local clearing code; empty when none was given. */
    public String bankLabel() {
        for (String key : new String[] {"name", "bic", "localClearingCode"}) {
            String v = text(bank, key);
            if (v != null) {
                return v;
            }
        }
        return "";
    }

    /**
     * Every identifier of the bank that is present, by field name: its name, BIC, local clearing code (ABA, IFSC, sort code) and any other
     * text the customer gave. Screening asks about each one on its own, so a clean name cannot cover a sanctioned BIC.
     */
    public Map<String, String> bankIdentifiers() {
        Map<String, String> out = new LinkedHashMap<>();
        bank.forEach((k, v) -> {
            if (v instanceof String t && !t.isBlank()) {
                out.put(k, t.trim());
            }
        });
        return out;
    }

    /** The account the money goes to, as the customer typed it (IBAN, account number or proxy value); never printed or shown unmasked. */
    String accountRef() {
        String iban = text(beneficiary, "iban");
        if (iban != null) {
            return iban;
        }
        String number = text(beneficiary, "accountNumber");
        if (number != null) {
            return number;
        }
        return beneficiary.get("proxy") instanceof Map<?, ?> p && p.get("value") instanceof String v ? v : null;
    }

    /** Only the last four characters of the account, IBAN or proxy value stay; with none given, three stars. */
    public String maskedAccount() {
        return ExternalCreditor.maskAccountNumber(accountRef());
    }

    public String maskedName() {
        return ExternalCreditor.maskName(beneficiaryName());
    }

    /** The creditor as payments' order contract names it, except the route (payments checks it against the payment type). */
    public Map<String, Object> toMap() {
        Map<String, Object> out = boundFields();
        if (creditorRef != null) {
            out.put("creditorRef", creditorRef);
        }
        return out;
    }

    /** Reads what {@link #toMap()} wrote, checking it again. */
    public static OverseasCreditor fromMap(Map<String, Object> m) {
        Object amount = m.get("creditAmount");
        if (!(amount instanceof Map<?, ?> a) || !(a.get("currency") instanceof String currency) || !(a.get("amountMinor") instanceof Number minor)) {
            throw new Invalid("creditAmount", "creditAmount must carry currency and amountMinor");
        }
        return new OverseasCreditor((String) m.get("country"), asMap(m.get("beneficiary")), asMap(m.get("bank")), (String) m.get("quoteId"),
                Money.ofMinor(currency, minor.longValue()), (String) m.get("chargeBearer"), (String) m.get("purposeCode"), (String) m.get("creditorRef"));
    }

    @Override
    public String toString() {
        return "OverseasCreditor[country=" + country + ", beneficiary=" + maskedName() + ", account=" + maskedAccount() + ", bank=" + bankLabel()
                + ", quoteId=" + quoteId + ", creditAmount=" + creditAmount + "]";
    }

    private static void checkIdentifiers(Map<String, Object> beneficiary, Map<String, Object> bank) {
        matches("beneficiary.accountNumber", text(beneficiary, "accountNumber"), 34, ACCOUNT, "letters and digits only, in groups joined by single hyphens");
        matches("beneficiary.iban", text(beneficiary, "iban"), 34, IBAN, "a valid IBAN shape in capitals");
        if (beneficiary.get("proxy") instanceof Map<?, ?> p) {
            matches("beneficiary.proxy.method", p.get("method") instanceof String s ? s : null, 40, METHOD, "capital letters, digits and _ only");
            if (!(p.get("method") instanceof String) || !(p.get("value") instanceof String v) || v.isBlank()) {
                throw new Invalid("beneficiary.proxy", "beneficiary.proxy needs a method and a value");
            }
            if (v.length() > PROXY_VALUE_MAX) {
                throw new Invalid("beneficiary.proxy.value", "beneficiary.proxy.value must be at most " + PROXY_VALUE_MAX + " characters");
            }
        }
        matches("bank.bic", text(bank, "bic"), 11, Pattern.compile("[A-Z]{6}[A-Z0-9]{2}(?:[A-Z0-9]{3})?"), "a BIC in capitals");
        matches("bank.localClearingCode", text(bank, "localClearingCode"), 35, CODE, "letters and digits only");
    }

    private static void checkName(String field, String value) {
        if (value.codePointCount(0, value.length()) > NAME_MAX) {
            throw new Invalid(field, field + " must be at most " + NAME_MAX + " characters");
        }
        if (!NAME.matcher(value).matches()) {
            throw new Invalid(field, field + " may contain letters, digits, spaces and . , ' / & ( ) - only");
        }
    }

    private static void matches(String field, String value, int max, Pattern allowed, String charset) {
        if (value == null) {
            return;
        }
        if (value.length() > max) {
            throw new Invalid(field, field + " must be at most " + max + " characters");
        }
        if (!allowed.matcher(value).matches()) {
            throw new Invalid(field, field + " may contain " + charset);
        }
    }

    /** A copy of the map with every value a bounded string or, for {@code address} and {@code proxy}, one more bounded map. */
    private static Map<String, Object> map(String field, Map<String, Object> in, boolean required, int depth) {
        if (in == null || in.isEmpty()) {
            if (required) {
                throw new Invalid(field, field + " is required");
            }
            return Map.of();
        }
        if (in.size() > MAP_ENTRIES_MAX) {
            throw new Invalid(field, field + " holds too many fields");
        }
        Map<String, Object> out = new LinkedHashMap<>();
        in.forEach((k, v) -> {
            String path = field + "." + k;
            if (k == null || !KEY.matcher(k).matches()) {
                throw new Invalid(field, field + " has a field name that is not allowed");
            }
            if (v == null) {
                return;
            }
            if (v instanceof String s) {
                String t = trim(path, s);
                if (t == null || t.isEmpty()) {
                    return;
                }
                if (t.codePointCount(0, t.length()) > VALUE_MAX || !t.codePoints().allMatch(CreditorBinding::allowed)) {
                    throw new Invalid(path, path + " is too long or has a character that is not allowed");
                }
                out.put(k, t);
            } else if (v instanceof Map<?, ?> nested && depth > 0 && NESTED.contains(k)) {
                @SuppressWarnings("unchecked")
                Map<String, Object> inner = (Map<String, Object>) nested;
                Map<String, Object> cleaned = map(path, inner, false, depth - 1);
                if (!cleaned.isEmpty()) {
                    out.put(k, cleaned);
                }
            } else {
                throw new Invalid(path, path + " must be text");
            }
        });
        if (required && out.isEmpty()) {
            throw new Invalid(field, field + " is required");
        }
        return Map.copyOf(out);
    }

    @SuppressWarnings("unchecked")
    private static Map<String, Object> asMap(Object o) {
        return o instanceof Map<?, ?> m ? (Map<String, Object>) m : null;
    }

    private static String text(Map<String, Object> m, String key) {
        return m != null && m.get(key) instanceof String s && !s.isBlank() ? s : null;
    }

    private static String require(String field, String value, int max, Pattern allowed, String charset) {
        if (value == null || value.isEmpty()) {
            throw new Invalid(field, field + " is required");
        }
        matches(field, value, max, allowed, charset);
        return value;
    }

    private static String optional(String field, String value, int max, Pattern allowed, String charset) {
        if (value == null || value.isEmpty()) {
            return null;
        }
        matches(field, value, max, allowed, charset);
        return value;
    }

    /** NFC, then the spaces at both ends removed; null when nothing is left. A lone surrogate is refused. */
    private static String trim(String field, String s) {
        try {
            return CreditorBinding.normalise(field, s);
        } catch (CreditorBinding.Invalid e) {
            throw new Invalid(field, field + " is not valid text");
        }
    }

    /** A value that is missing, too long or has a character outside the allow-list. The message never echoes it. */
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
