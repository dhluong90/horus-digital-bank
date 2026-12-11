package com.horus.bap.payments.domain.model.qr;

import com.horus.bap.commons.money.Money;
import com.horus.bap.payments.domain.model.qr.QrPayloadInvalid.Reason;
import java.math.BigDecimal;
import java.time.DateTimeException;
import java.time.LocalDate;
import java.time.format.DateTimeFormatter;
import java.nio.charset.StandardCharsets;
import java.util.Currency;
import java.util.LinkedHashMap;
import java.util.Map;

/**
 * A closed decoder of SGQR (EMVCo merchant-presented) payloads, contract {@code CreateProxyLookupRequest.qrPayload} (#364).
 *
 * <ul>
 *   <li>The length is bounded before anything else is read.</li>
 *   <li>The CRC (tag 63, CRC-16/CCITT-FALSE) is checked before any other tag is read.</li>
 *   <li>Every TLV length must fall inside its enclosing value.</li>
 *   <li>At most two levels: the payload and one level of templates (26 to 51, 62, 64). A value inside a template is never parsed
 *       again, so deeper nesting stays opaque text.</li>
 *   <li>It does no I/O: a URL or file name in a payload is only text.</li>
 * </ul>
 * Failures name only {@link Reason#FORMAT}, {@link Reason#CRC} or {@link Reason#LENGTH}.
 */
public final class SgqrDecoder {

    /** The contract bound of {@code qrPayload}. */
    public static final int MAX_LENGTH = 1024;
    private static final int CRC_FIELD_LENGTH = 8;
    private static final String CRC_TAG_HEADER = "6304";
    private static final String PAYNOW_GUID = "SG.PAYNOW";
    /** PayNow QR proxy type codes (PayNow QR specification). */
    private static final Map<String, String> PAYNOW_PROXY_TYPES = Map.of("0", "MOBILE", "2", "UEN");
    private static final int MAX_AMOUNT_LENGTH = 13;

    public DecodedQr decode(String payload) {
        if (payload == null || payload.isEmpty() || payload.length() > MAX_LENGTH) {
            throw new QrPayloadInvalid(Reason.LENGTH);
        }
        for (int i = 0; i < payload.length(); i++) {
            char c = payload.charAt(i);
            if (c < 0x20 || c > 0x7E) {
                throw new QrPayloadInvalid(Reason.FORMAT);
            }
        }
        checkCrc(payload);
        Map<String, String> top = parse(payload);
        String lastTag = top.keySet().stream().reduce((a, b) -> b).orElse("");
        String firstTag = top.keySet().iterator().next();
        if (!"00".equals(firstTag) || !"63".equals(lastTag) || !"01".equals(top.get("00"))) {
            throw new QrPayloadInvalid(Reason.FORMAT);
        }
        String proxyType = DecodedQr.UNSUPPORTED;
        String proxyValue = null;
        boolean editable = true;
        LocalDate expiry = null;
        for (int tag = 26; tag <= 51; tag++) {
            String template = top.get(String.format("%02d", tag));
            if (template == null) {
                continue;
            }
            Map<String, String> account = parse(template);
            if (PAYNOW_GUID.equalsIgnoreCase(account.get("00"))) {
                String type = PAYNOW_PROXY_TYPES.get(account.getOrDefault("01", ""));
                String value = account.get("02");
                if (type != null && value != null && !value.isBlank()) {
                    proxyType = type;
                    proxyValue = value;
                }
                editable = !"0".equals(account.get("03"));
                expiry = expiry(account.get("04"));
                break;
            }
        }
        if (top.containsKey("64")) {
            parse(top.get("64"));
        }
        Money amount = amount(top.get("53"), top.get("54"));
        String reference = null;
        if (top.containsKey("62")) {
            Map<String, String> extra = parse(top.get("62"));
            reference = extra.getOrDefault("01", extra.get("05"));
        }
        return new DecodedQr(proxyType, proxyValue, top.get("59"), amount, reference, amount == null || editable, expiry);
    }

    /** The PayNow expiry date: exactly eight digits, a real calendar date. */
    private static LocalDate expiry(String text) {
        if (text == null) {
            return null;
        }
        if (text.length() != 8 || !digits(text)) {
            throw new QrPayloadInvalid(Reason.FORMAT);
        }
        try {
            return LocalDate.parse(text, DateTimeFormatter.BASIC_ISO_DATE);
        } catch (DateTimeException e) {
            throw new QrPayloadInvalid(Reason.FORMAT);
        }
    }

    private static void checkCrc(String payload) {
        int crcAt = payload.length() - CRC_FIELD_LENGTH;
        if (crcAt < 0 || !payload.startsWith(CRC_TAG_HEADER, crcAt)) {
            throw new QrPayloadInvalid(Reason.CRC);
        }
        String given = payload.substring(crcAt + CRC_TAG_HEADER.length());
        String expected = crcHex(payload.substring(0, crcAt + CRC_TAG_HEADER.length()));
        if (!expected.equalsIgnoreCase(given)) {
            throw new QrPayloadInvalid(Reason.CRC);
        }
    }

    /** Parses one TLV level. Tags and lengths are two decimal digits; a value must end inside {@code text}; tags are unique. */
    private static Map<String, String> parse(String text) {
        Map<String, String> fields = new LinkedHashMap<>();
        int at = 0;
        while (at < text.length()) {
            if (at + 4 > text.length()) {
                throw new QrPayloadInvalid(Reason.LENGTH);
            }
            String tag = text.substring(at, at + 2);
            String len = text.substring(at + 2, at + 4);
            if (!digits(tag) || !digits(len)) {
                throw new QrPayloadInvalid(Reason.FORMAT);
            }
            int length = Integer.parseInt(len);
            int end = at + 4 + length;
            if (length == 0 || end > text.length()) {
                throw new QrPayloadInvalid(Reason.LENGTH);
            }
            if (fields.putIfAbsent(tag, text.substring(at + 4, end)) != null) {
                throw new QrPayloadInvalid(Reason.FORMAT);
            }
            at = end;
        }
        return fields;
    }

    private static Money amount(String currencyCode, String amountText) {
        if (amountText == null) {
            return null;
        }
        if (currencyCode == null || currencyCode.length() != 3 || !digits(currencyCode)
            || amountText.length() > MAX_AMOUNT_LENGTH || !decimal(amountText)) {
            throw new QrPayloadInvalid(Reason.FORMAT);
        }
        int numeric = Integer.parseInt(currencyCode);
        Currency currency = Currency.getAvailableCurrencies().stream()
            .filter(c -> c.getNumericCode() == numeric && c.getDefaultFractionDigits() >= 0)
            .findFirst()
            .orElseThrow(() -> new QrPayloadInvalid(Reason.FORMAT));
        BigDecimal value = new BigDecimal(amountText);
        if (value.signum() <= 0 || value.scale() > currency.getDefaultFractionDigits()) {
            throw new QrPayloadInvalid(Reason.FORMAT);
        }
        return new Money(currency, value);
    }

    private static boolean digits(String s) {
        if (s.isEmpty()) {
            return false;
        }
        for (int i = 0; i < s.length(); i++) {
            if (s.charAt(i) < '0' || s.charAt(i) > '9') {
                return false;
            }
        }
        return true;
    }

    /** Digits with at most one decimal point that is neither first nor last. */
    private static boolean decimal(String s) {
        int point = s.indexOf('.');
        if (point < 0) {
            return digits(s);
        }
        return point > 0 && point < s.length() - 1 && s.indexOf('.', point + 1) < 0
            && digits(s.substring(0, point)) && digits(s.substring(point + 1));
    }

    /** CRC-16/CCITT-FALSE (poly 0x1021, init 0xFFFF), four upper-case hex digits. */
    static String crcHex(String text) {
        int crc = 0xFFFF;
        for (byte b : text.getBytes(StandardCharsets.US_ASCII)) {
            crc ^= (b & 0xFF) << 8;
            for (int bit = 0; bit < 8; bit++) {
                crc = (crc & 0x8000) != 0 ? (crc << 1) ^ 0x1021 : crc << 1;
                crc &= 0xFFFF;
            }
        }
        return String.format("%04X", crc);
    }
}
