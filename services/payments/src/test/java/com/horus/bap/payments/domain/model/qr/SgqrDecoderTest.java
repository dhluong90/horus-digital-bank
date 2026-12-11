package com.horus.bap.payments.domain.model.qr;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import com.horus.bap.commons.money.Money;
import com.horus.bap.payments.domain.model.qr.QrPayloadInvalid.Reason;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.Random;
import org.junit.jupiter.api.Test;

/** Hostile-payload tests of the SGQR decoder (#364, contract {@code CreateProxyLookupRequest.qrPayload}). */
class SgqrDecoderTest {

    private final SgqrDecoder decoder = new SgqrDecoder();

    static String tlv(String tag, String value) {
        return tag + String.format("%02d", value.length()) + value;
    }

    /** Appends tag 63 with the CRC over everything before it, as a QR generator does. */
    static String signed(String body) {
        String head = body + "6304";
        return head + SgqrDecoder.crcHex(head);
    }

    static String payNow(String proxyTypeCode, String proxy, String editable) {
        return tlv("26", tlv("00", "SG.PAYNOW") + tlv("01", proxyTypeCode) + tlv("02", proxy) + tlv("03", editable));
    }

    /** Kopi Corner's counter QR: UEN 201912345K, SGD 12.50 fixed, invoice reference. */
    static final String KOPI_CORNER = signed(tlv("00", "01") + tlv("01", "12") + payNow("2", "201912345K", "0")
        + tlv("52", "0000") + tlv("53", "702") + tlv("54", "12.50") + tlv("58", "SG") + tlv("59", "KOPI CORNER PTE LTD")
        + tlv("60", "Singapore") + tlv("62", tlv("01", "INV-2026-0042")));

    @Test
    void crcIsCcittFalse() {
        assertThat(SgqrDecoder.crcHex("123456789")).isEqualTo("29B1");
    }

    @Test
    void aMerchantQrWithAFixedAmountDecodes() {
        DecodedQr qr = decoder.decode(KOPI_CORNER);

        assertThat(qr.proxyType()).isEqualTo("UEN");
        assertThat(qr.proxyValue()).isEqualTo("201912345K");
        assertThat(qr.merchantName()).isEqualTo("KOPI CORNER PTE LTD");
        assertThat(qr.amount()).isEqualTo(Money.ofMinor("SGD", 1250));
        assertThat(qr.reference()).isEqualTo("INV-2026-0042");
        assertThat(qr.amountEditable()).isFalse();
    }

    @Test
    void aPersonalMobileQrWithoutAmountIsEditable() {
        DecodedQr qr = decoder.decode(signed(tlv("00", "01") + tlv("01", "11") + payNow("0", "+6591234567", "1") + tlv("58", "SG")));

        assertThat(qr.proxyType()).isEqualTo("MOBILE");
        assertThat(qr.proxyValue()).isEqualTo("+6591234567");
        assertThat(qr.amount()).isNull();
        assertThat(qr.amountEditable()).isTrue();
    }

    private static String withExpiry(String expiry) {
        return signed(tlv("00", "01") + tlv("01", "11")
            + tlv("26", tlv("00", "SG.PAYNOW") + tlv("01", "2") + tlv("02", "201912345K") + tlv("03", "1") + tlv("04", expiry))
            + tlv("53", "702") + tlv("59", "KOPI CORNER PTE LTD"));
    }

    @Test
    void thePayNowExpiryDateIsReadAsACalendarDate() {
        DecodedQr qr = decoder.decode(withExpiry("20261231"));
        assertThat(qr.expiry()).isEqualTo(java.time.LocalDate.of(2026, 12, 31));
        assertThat(decoder.decode(KOPI_CORNER).expiry()).isNull();
    }

    @Test
    void aMalformedExpiryIsAFormatError() {
        for (String bad : new String[] {"2026123", "202612311", "20261301", "20260230", "2026-12-3", "2O261231", "00000000"}) {
            assertReason(withExpiry(bad), Reason.FORMAT);
        }
    }

    @Test
    void aLowerCaseCrcIsAccepted() {
        String lower = KOPI_CORNER.substring(0, KOPI_CORNER.length() - 4) + KOPI_CORNER.substring(KOPI_CORNER.length() - 4).toLowerCase();
        assertThat(decoder.decode(lower).proxyType()).isEqualTo("UEN");
    }

    @Test
    void theCrcIsCheckedBeforeAnyTag() {
        String brokenCrc = KOPI_CORNER.substring(0, KOPI_CORNER.length() - 4) + "0000";
        assertReason(brokenCrc, Reason.CRC);
        // A changed amount with the old CRC
        assertReason(KOPI_CORNER.replace("12.50", "92.50"), Reason.CRC);
        // No tag 63 at all, and a payload whose tags are garbage but whose tail is not a CRC field
        assertReason(tlv("00", "01") + tlv("59", "KOPI CORNER PTE LTD"), Reason.CRC);
        assertReason("ZZZZ" + KOPI_CORNER.substring(4, KOPI_CORNER.length() - 4) + "FFFF", Reason.CRC);
    }

    @Test
    void lengthsMustStayInsideThePayloadAndItsBound() {
        assertReason("", Reason.LENGTH);
        assertReason(null, Reason.LENGTH);
        assertReason("0".repeat(SgqrDecoder.MAX_LENGTH + 1), Reason.LENGTH);
        // Tag 59 claims 99 characters; the payload ends first
        assertReason(signed(tlv("00", "01") + "5999KOPI"), Reason.LENGTH);
        // A template whose inner length runs past the template
        assertReason(signed(tlv("00", "01") + tlv("26", "0009SG.PAYNOW" + "0150")), Reason.LENGTH);
    }

    @Test
    void malformedStructureIsAFormatError() {
        assertReason(signed(tlv("00", "01") + "A1" + "03" + "abc"), Reason.FORMAT);
        assertReason(signed(tlv("01", "12") + tlv("00", "01")), Reason.FORMAT);
        assertReason(signed(tlv("00", "01") + tlv("59", "ONE") + tlv("59", "TWO")), Reason.FORMAT);
        assertReason(signed(tlv("00", "01") + tlv("59", "KOPIé")), Reason.FORMAT);
        assertReason(signed(tlv("00", "01") + tlv("53", "702") + tlv("54", "1e9")), Reason.FORMAT);
        assertReason(signed(tlv("00", "01") + tlv("53", "702") + tlv("54", "12.505")), Reason.FORMAT);
        assertReason(signed(tlv("00", "01") + tlv("54", "12.50")), Reason.FORMAT);
        // CRC field present in the tail of another tag's value: tag 63 must be the last tag of its own
        assertReason(signed(tlv("00", "01") + "5912KOPI"), Reason.FORMAT);
    }

    @Test
    void aThirdLevelOfNestingStaysOpaqueText() {
        String nested = tlv("00", tlv("00", tlv("00", "DEEP")));
        DecodedQr qr = decoder.decode(signed(tlv("00", "01") + payNow("0", nested, "1")));
        assertThat(qr.proxyValue()).isEqualTo(nested);
    }

    @Test
    void anUnknownSchemeOrProxyTypeIsUnsupportedNotInvalid() {
        DecodedQr otherScheme = decoder.decode(signed(tlv("00", "01") + tlv("26", tlv("00", "COM.EXAMPLE.PAY") + tlv("01", "ABC"))));
        assertThat(otherScheme.proxySupported()).isFalse();
        DecodedQr vpa = decoder.decode(signed(tlv("00", "01") + payNow("5", "ab@vpa", "1")));
        assertThat(vpa.proxySupported()).isFalse();
        assertThat(vpa.proxyValue()).isNull();
    }

    @Test
    void aUrlInThePayloadIsOnlyText() throws Exception {
        String url = "http://169.254.169.254/latest";
        assertThat(decoder.decode(signed(tlv("00", "01") + payNow("2", "201912345K", "1") + tlv("59", url))).merchantName())
            .isEqualTo(url);
        String source = Files.readString(Path.of(
            "src/main/java/com/horus/bap/payments/domain/model/qr/SgqrDecoder.java"));
        assertThat(source).doesNotContain("java.net", "java.io", "java.nio.file", "Class.forName", "getMethod(");
    }

    @Test
    void seededMutationsOnlyEverFailAsQrPayloadInvalid() {
        Random random = new Random(364L);
        for (int i = 0; i < 5_000; i++) {
            StringBuilder mutated = new StringBuilder(KOPI_CORNER);
            int edits = 1 + random.nextInt(3);
            for (int e = 0; e < edits; e++) {
                int at = random.nextInt(mutated.length());
                switch (random.nextInt(3)) {
                    case 0 -> mutated.setCharAt(at, (char) (0x20 + random.nextInt(0x5F)));
                    case 1 -> mutated.deleteCharAt(at);
                    default -> mutated.insert(at, (char) ('0' + random.nextInt(10)));
                }
            }
            String payload = random.nextBoolean() ? mutated.toString() : resign(mutated.toString());
            try {
                decoder.decode(payload);
            } catch (QrPayloadInvalid expected) {
                assertThat(expected.getMessage()).isEqualTo("The QR code could not be read.");
            }
        }
    }

    private static String resign(String payload) {
        return payload.length() < 8 ? payload : signed(payload.substring(0, payload.length() - 8));
    }

    private void assertReason(String payload, Reason reason) {
        assertThatThrownBy(() -> decoder.decode(payload))
            .isInstanceOfSatisfying(QrPayloadInvalid.class, e -> {
                assertThat(e.reason()).isEqualTo(reason);
                assertThat(e.getMessage()).isEqualTo("The QR code could not be read.");
            });
    }
}
