package com.horus.bap.commons.binding;

import java.math.BigInteger;
import java.nio.charset.StandardCharsets;
import java.security.GeneralSecurityException;
import java.text.Normalizer;
import java.util.HexFormat;
import java.util.Map;
import java.util.Optional;
import java.util.TreeMap;
import java.util.regex.Pattern;
import javax.crypto.Mac;
import javax.crypto.spec.SecretKeySpec;

/**
 * The digest an overseas order is bound to (ADR-0014). The customer confirms a masked view; the step-up is bound to this value, so a
 * beneficiary swapped after the confirmation makes iam refuse the token. {@code payment-process} makes it once at accept, {@code payments}
 * makes it from the bytes it receives and stores it, and the BFF only relays it.
 *
 * <h2>Reference</h2>
 * {@code "OVERSEAS1:" + kid + ":" + lowercase hex HMAC-SHA256(key[tenant, kid], bindingBytes)}. The prefix versions the grammar: a
 * parser refuses any other prefix, and a new grammar takes a new prefix and a new domain tag.
 *
 * <h2>Binding bytes, version 1</h2>
 * UTF-8 of {@code HORUS-OVERSEAS-CREDITOR-V1 LF}, then {@code S<n>:<tenantId> LF}, {@code S<n>:<paymentId> LF},
 * {@code S<n>:<type> LF}, then the creditor map. {@code n} is always the number of UTF-8 bytes that follow.
 * <ul>
 *   <li>A map is {@code {} then its entries sorted by the UTF-8 bytes of the key, then {@code }}. An entry is
 *       {@code <n>:<key>=<value>;}.</li>
 *   <li>A value is a scalar {@code S<n>:<text>} or a map. No null, no list, no number: {@code creditAmount.amountMinor} is written as
 *       text in base 10 with no sign and no leading zero. An absent field is omitted; there is no empty map.</li>
 *   <li>Only the fields of {@link #SHAPE} are allowed; any other field is refused, never ignored.</li>
 *   <li>Text is hashed exactly as stored: well-formed UTF-16, already NFC, no leading or trailing U+0020, no control, format
 *       ({@code Cf}), surrogate or unassigned character and no space other than U+0020. Nothing is normalised here; a value that is
 *       not in that form is refused.</li>
 * </ul>
 */
public final class CreditorBinding {

    public static final String PREFIX = "OVERSEAS1:";
    static final String DOMAIN = "HORUS-OVERSEAS-CREDITOR-V1";

    private static final Pattern TYPE = Pattern.compile("[A-Z][A-Z0-9_]{0,39}");
    private static final Pattern TENANT = Pattern.compile("[A-Za-z0-9_-]{1,64}");
    private static final Pattern REF = Pattern.compile("OVERSEAS1:([A-Za-z0-9_-]{1,16}):([0-9a-f]{64})");
    private static final Pattern AMOUNT = Pattern.compile("[1-9][0-9]{0,18}");

    private static final String SCALAR = "S";
    private static final String AMOUNT_TEXT = "N";

    /** The fields that may be bound. A value is {@code "S"} (text), {@code "N"} (whole number of minor units) or the fields of a map. */
    static final Map<String, Object> SHAPE = Map.of(
            "country", SCALAR,
            "quoteId", SCALAR,
            "chargeBearer", SCALAR,
            "purposeCode", SCALAR,
            "beneficiary", Map.of(
                    "name", SCALAR,
                    "accountNumber", SCALAR,
                    "iban", SCALAR,
                    "address", Map.of("streetName", SCALAR, "buildingNumber", SCALAR, "postCode", SCALAR, "townName", SCALAR, "country", SCALAR),
                    "proxy", Map.of("method", SCALAR, "value", SCALAR, "proxyLookupId", SCALAR)),
            "bank", Map.of("name", SCALAR, "bic", SCALAR, "localClearingCode", SCALAR),
            "creditAmount", Map.of("currency", SCALAR, "amountMinor", AMOUNT_TEXT));

    private CreditorBinding() {
    }

    /** The reference of an order: what the step-up is bound to. */
    public static String ref(Key key, String tenantId, String paymentId, String type, Map<String, Object> creditor) {
        byte[] bytes = bindingBytes(tenantId, paymentId, type, creditor);
        try {
            Mac mac = Mac.getInstance("HmacSHA256");
            mac.init(new SecretKeySpec(key.secret(), "HmacSHA256"));
            return PREFIX + key.kid() + ":" + HexFormat.of().formatHex(mac.doFinal(bytes));
        } catch (GeneralSecurityException e) {
            throw new IllegalStateException("HMAC-SHA256 is not available", e);
        }
    }

    /** The key id a reference was made with; empty for anything that is not a version 1 reference. */
    public static Optional<String> kidOf(String ref) {
        if (ref == null) {
            return Optional.empty();
        }
        var m = REF.matcher(ref);
        return m.matches() ? Optional.of(m.group(1)) : Optional.empty();
    }

    /** The exact bytes that are keyed; public so a test can pin the grammar. */
    public static byte[] bindingBytes(String tenantId, String paymentId, String type, Map<String, Object> creditor) {
        if (tenantId == null || !TENANT.matcher(tenantId).matches()) {
            throw new Invalid("tenantId", "is not a tenant id");
        }
        if (paymentId == null || !paymentId.matches("[A-Za-z0-9_.:-]{1,64}")) {
            throw new Invalid("paymentId", "is not a payment id");
        }
        if (type == null || !TYPE.matcher(type).matches()) {
            throw new Invalid("type", "is not a payment type");
        }
        StringBuilder sb = new StringBuilder(DOMAIN).append('\n');
        scalar(sb, tenantId).append('\n');
        scalar(sb, paymentId).append('\n');
        scalar(sb, type).append('\n');
        sb.append(body(creditor));
        return sb.toString().getBytes(StandardCharsets.UTF_8);
    }

    /**
     * Refuses a creditor that cannot be bound (an unknown field, a null, a value not in stored form, a missing required field) without
     * making anything. {@code payment-process} runs it when it builds the creditor, so a refusal is a 422 at accept and never a surprise
     * when the digest is made.
     */
    public static void check(Map<String, Object> creditor) {
        body(creditor);
    }

    private static String body(Map<String, Object> creditor) {
        StringBuilder sb = new StringBuilder();
        map(sb, creditor, SHAPE, "creditor");
        require(creditor, "country", "quoteId", "beneficiary", "creditAmount");
        require(asMap(creditor.get("creditAmount")), "currency", "amountMinor");
        return sb.toString();
    }

    /**
     * The one rule for text that is bound or shown: well-formed UTF-16, NFC, no leading or trailing U+0020. {@code payment-process} runs
     * it once at accept; the result is what is stored, sent to payments and the hub, and hashed. Returns {@code null} for a value that is
     * null or empty after trimming. Throws {@link Invalid} for a lone surrogate.
     */
    public static String normalise(String field, String raw) {
        if (raw == null) {
            return null;
        }
        for (int i = 0; i < raw.length(); i++) {
            char c = raw.charAt(i);
            if (Character.isHighSurrogate(c) && i + 1 < raw.length() && Character.isLowSurrogate(raw.charAt(i + 1))) {
                i++;
            } else if (Character.isSurrogate(c)) {
                throw new Invalid(field, "is not valid text");
            }
        }
        String nfc = Normalizer.normalize(raw, Normalizer.Form.NFC);
        int start = 0;
        int end = nfc.length();
        while (start < end && nfc.charAt(start) == ' ') {
            start++;
        }
        while (end > start && nfc.charAt(end - 1) == ' ') {
            end--;
        }
        String out = nfc.substring(start, end);
        return out.isEmpty() ? null : out;
    }

    /** True when a code point may appear in bound text: not control, format, space other than U+0020, surrogate or unassigned. */
    public static boolean allowed(int cp) {
        if (cp == ' ') {
            return true;
        }
        return switch (Character.getType(cp)) {
            case Character.CONTROL, Character.FORMAT, Character.SPACE_SEPARATOR, Character.LINE_SEPARATOR, Character.PARAGRAPH_SEPARATOR,
                 Character.SURROGATE, Character.UNASSIGNED -> false;
            default -> true;
        };
    }

    // ---- grammar --------------------------------------------------------------------------------------------------

    private static StringBuilder scalar(StringBuilder sb, String text) {
        return sb.append('S').append(text.getBytes(StandardCharsets.UTF_8).length).append(':').append(text);
    }

    @SuppressWarnings("unchecked")
    private static void map(StringBuilder sb, Map<String, Object> in, Map<String, Object> shape, String path) {
        if (in == null) {
            throw new Invalid(path, "is required");
        }
        TreeMap<byte[], String> order = new TreeMap<>(java.util.Arrays::compareUnsigned);
        for (String k : in.keySet()) {
            if (k == null || !shape.containsKey(k)) {
                throw new Invalid(path, "has a field that is not bound");
            }
            order.put(k.getBytes(StandardCharsets.UTF_8), k);
        }
        sb.append('{');
        for (String k : order.values()) {
            Object v = in.get(k);
            String at = path + "." + k;
            Object kind = shape.get(k);
            if (v == null) {
                throw new Invalid(at, "must be absent, not null");
            }
            StringBuilder entry = new StringBuilder();
            if (kind instanceof Map<?, ?> nested) {
                if (!(v instanceof Map<?, ?> m) || m.isEmpty()) {
                    throw new Invalid(at, "must be a map with at least one field");
                }
                map(entry, (Map<String, Object>) m, (Map<String, Object>) nested, at);
            } else if (AMOUNT_TEXT.equals(kind)) {
                entry.append(amount(at, v));
            } else {
                entry.append(text(at, v));
            }
            sb.append(k.getBytes(StandardCharsets.UTF_8).length).append(':').append(k).append('=').append(entry).append(';');
        }
        sb.append('}');
    }

    private static String text(String at, Object v) {
        if (!(v instanceof String s) || s.isEmpty()) {
            throw new Invalid(at, "must be text");
        }
        if (!s.equals(normalise(at, s))) {
            throw new Invalid(at, "is not in stored form (NFC, no space at either end)");
        }
        s.codePoints().forEach(cp -> {
            if (!allowed(cp)) {
                throw new Invalid(at, "has a character that is not allowed");
            }
        });
        return new StringBuilder().append('S').append(s.getBytes(StandardCharsets.UTF_8).length).append(':').append(s).toString();
    }

    private static String amount(String at, Object v) {
        String digits;
        if (v instanceof Integer || v instanceof Long || v instanceof Short || v instanceof Byte || v instanceof BigInteger) {
            digits = v.toString();
        } else {
            throw new Invalid(at, "must be a whole number of minor units");
        }
        if (!AMOUNT.matcher(digits).matches() || new BigInteger(digits).bitLength() > 63) {
            throw new Invalid(at, "must be a positive whole number of minor units");
        }
        return "S" + digits.length() + ":" + digits;
    }

    @SuppressWarnings("unchecked")
    private static Map<String, Object> asMap(Object o) {
        return o instanceof Map<?, ?> m ? (Map<String, Object>) m : Map.of();
    }

    private static void require(Map<String, Object> m, String... keys) {
        for (String k : keys) {
            if (!m.containsKey(k)) {
                throw new Invalid(k, "is required");
            }
        }
    }

    /** A field that cannot be bound. The message never carries the value. */
    public static final class Invalid extends IllegalArgumentException {
        private final String field;

        public Invalid(String field, String message) {
            super(field + " " + message);
            this.field = field;
        }

        public String field() {
            return field;
        }
    }
}
