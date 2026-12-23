package com.horus.bap.commons.binding;

import static org.junit.jupiter.api.Assertions.assertArrayEquals;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.net.URISyntaxException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Path;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.Map;
import java.util.Optional;
import java.util.Random;
import java.util.Set;
import org.junit.jupiter.api.Test;

/** The grammar of ADR-0014: golden vectors, the exact bytes, every refusal, and that any one change moves the digest. */
class CreditorBindingTest {

    private static final Vectors VECTORS = new Vectors();

    private static Key key(String kid) throws URISyntaxException {
        var keys = new FileCreditorKeys(Path.of(CreditorBindingTest.class.getResource("/binding/creditor-keys-test.properties").toURI()));
        return keys.find("bank-a", kid).orElseThrow();
    }

    private static String ref(Vectors.Vector v) throws URISyntaxException {
        return CreditorBinding.ref(key(v.kid()), v.tenantId(), v.paymentId(), v.type(), v.creditor());
    }

    @Test
    void theThreeGoldenVectorsGiveTheirReferences() throws Exception {
        for (String name : new String[] {"v1", "v2", "v3"}) {
            var v = VECTORS.get(name);
            assertEquals(v.expected(), ref(v), name);
            assertTrue(v.expected().matches("OVERSEAS1:k1:[0-9a-f]{64}"));
        }
    }

    @Test
    void theSameBeneficiaryOnTwoPaymentIdsGivesTwoDigests() throws Exception {
        var one = VECTORS.get("v1");
        var other = VECTORS.get("v4");
        assertEquals(one.creditor(), other.creditor());
        assertEquals(other.expected(), ref(other));
        assertNotEquals(one.expected(), ref(other));
    }

    @Test
    void theBytesAreThoseTheGrammarSays() {
        Map<String, Object> creditor = new LinkedHashMap<>();
        creditor.put("quoteId", "q-1");
        creditor.put("country", "US");
        creditor.put("beneficiary", Map.of("name", "Jo"));
        creditor.put("creditAmount", Map.of("currency", "USD", "amountMinor", 100000L));
        // keys sort by their bytes: beneficiary, country, creditAmount ("co" before "cr"), quoteId
        String expected = "HORUS-OVERSEAS-CREDITOR-V1\nS6:bank-a\nS5:pmt_1\nS12:SG_SWIFT_OUT\n"
                + "{11:beneficiary={4:name=S2:Jo;};7:country=S2:US;"
                + "12:creditAmount={11:amountMinor=S6:100000;8:currency=S3:USD;};7:quoteId=S3:q-1;}";
        assertArrayEquals(expected.getBytes(StandardCharsets.UTF_8), CreditorBinding.bindingBytes("bank-a", "pmt_1", "SG_SWIFT_OUT", creditor));
    }

    @Test
    void aLengthIsInUtf8BytesNotCharacters() {
        Map<String, Object> creditor = Map.of("country", "DE", "quoteId", "q", "beneficiary", Map.of("name", "Müller"),
                "creditAmount", Map.of("currency", "EUR", "amountMinor", 5L));
        String bytes = new String(CreditorBinding.bindingBytes("bank-a", "pmt_1", "SG_SWIFT_OUT", creditor), StandardCharsets.UTF_8);
        assertTrue(bytes.contains("4:name=S7:Müller;"), "seven bytes for six characters");
    }

    @Test
    void theKeyIdIsInTheReferenceAndAnotherKeyGivesAnotherDigest() throws Exception {
        var v = VECTORS.get("v1");
        String k1 = ref(v);
        String k2 = CreditorBinding.ref(key("k2"), v.tenantId(), v.paymentId(), v.type(), v.creditor());
        assertEquals(Optional.of("k1"), CreditorBinding.kidOf(k1));
        assertEquals(Optional.of("k2"), CreditorBinding.kidOf(k2));
        assertNotEquals(k1.substring(k1.lastIndexOf(':')), k2.substring(k2.lastIndexOf(':')));
    }

    @Test
    void aReferenceOfAnotherVersionOrShapeIsNotParsed() {
        assertEquals(Optional.empty(), CreditorBinding.kidOf("OVERSEAS2:k1:" + "a".repeat(64)));
        assertEquals(Optional.empty(), CreditorBinding.kidOf("OVERSEAS:" + "a".repeat(64)));
        assertEquals(Optional.empty(), CreditorBinding.kidOf("OVERSEAS1:k1:" + "A".repeat(64)));
        assertEquals(Optional.empty(), CreditorBinding.kidOf("OVERSEAS1:k1:abc"));
        assertEquals(Optional.empty(), CreditorBinding.kidOf(null));
    }

    @Test
    void theTypeAndTheTenantAndThePaymentAreBound() throws Exception {
        var v = VECTORS.get("v1");
        String base = ref(v);
        Key k = key("k1");
        assertNotEquals(base, CreditorBinding.ref(k, v.tenantId(), v.paymentId(), "SG_XB_PAYNOW", v.creditor()));
        assertNotEquals(base, CreditorBinding.ref(k, "bank-b", v.paymentId(), v.type(), v.creditor()));
    }

    @Test
    void anyOneChangedFieldMovesTheDigest() throws Exception {
        // Seeded, in-house generator: change one leaf of a random valid creditor and the digest must change.
        Random random = new Random(20261222L);
        Key k = key("k1");
        for (int round = 0; round < 200; round++) {
            Map<String, Object> creditor = randomCreditor(random);
            String before = CreditorBinding.ref(k, "bank-a", "pmt_1", "SG_SWIFT_OUT", creditor);
            Map<String, Object> changed = deepCopy(creditor);
            String path = mutateOneLeaf(changed, random);
            assertNotEquals(before, CreditorBinding.ref(k, "bank-a", "pmt_1", "SG_SWIFT_OUT", changed), "changing " + path);
        }
    }

    @Test
    void theDigestNeverCarriesTheBeneficiaryText() throws Exception {
        Random random = new Random(7L);
        Key k = key("k1");
        for (int round = 0; round < 50; round++) {
            Map<String, Object> creditor = randomCreditor(random);
            String ref = CreditorBinding.ref(k, "bank-a", "pmt_1", "SG_SWIFT_OUT", creditor);
            String account = (String) ((Map<?, ?>) creditor.get("beneficiary")).get("accountNumber");
            assertFalse(ref.contains(account));
            assertFalse(ref.contains((String) ((Map<?, ?>) creditor.get("beneficiary")).get("name")));
        }
    }

    // ---- refusals -------------------------------------------------------------------------------------------------

    private static Map<String, Object> valid() {
        Map<String, Object> bene = new LinkedHashMap<>();
        bene.put("name", "Jane Roe");
        bene.put("accountNumber", "483920115577");
        Map<String, Object> c = new LinkedHashMap<>();
        c.put("country", "US");
        c.put("beneficiary", bene);
        c.put("quoteId", "q-1");
        c.put("creditAmount", new LinkedHashMap<>(Map.of("currency", "USD", "amountMinor", 100000L)));
        return c;
    }

    private static void refused(Map<String, Object> creditor, String field) {
        var e = assertThrows(CreditorBinding.Invalid.class, () -> CreditorBinding.bindingBytes("bank-a", "pmt_1", "SG_SWIFT_OUT", creditor));
        assertTrue(e.field().contains(field), e.field());
    }

    @SuppressWarnings("unchecked")
    private static Map<String, Object> bene(Map<String, Object> c) {
        return (Map<String, Object>) c.get("beneficiary");
    }

    @Test
    void anUnknownFieldIsRefusedNotIgnored() {
        var c = valid();
        bene(c).put("nickname", "JR");
        refused(c, "beneficiary");
        var top = valid();
        top.put("route", "SWIFT");
        refused(top, "creditor");
    }

    @Test
    void aNullAListANumberForTextAndAnEmptyMapAreRefused() {
        var withNull = valid();
        bene(withNull).put("iban", null);
        refused(withNull, "iban");
        var list = valid();
        bene(list).put("name", java.util.List.of("Jane"));
        refused(list, "name");
        var number = valid();
        bene(number).put("accountNumber", 483920115577L);
        refused(number, "accountNumber");
        var emptyMap = valid();
        emptyMap.put("bank", Map.of());
        refused(emptyMap, "bank");
        var empty = valid();
        bene(empty).put("iban", "");
        refused(empty, "iban");
    }

    @Test
    void textMustAlreadyBeInStoredForm() {
        for (String bad : new String[] {" Jane Roe", "Jane Roe ", "Zoë"}) {
            var c = valid();
            bene(c).put("name", bad);
            refused(c, "name");
        }
        var lone = valid();
        bene(lone).put("name", "Jane\ud800");
        refused(lone, "name");
    }

    @Test
    void controlFormatSpaceSurrogateAndUnassignedCharactersAreRefusedOneClassAtATime() {
        int[] samples = {
            0x0007,   // Cc control
            0x200B, 0x200C, 0x200D, 0x2060, 0xFEFF,   // Cf zero width and joiners, word joiner, byte order mark
            0x202A, 0x202E, 0x2066, 0x2069,           // Cf bidirectional embeddings, overrides and isolates
            0x00A0, 0x2003, 0x3000,                   // Zs no-break, em and ideographic space
            0x2028, 0x2029,                           // Zl, Zp
            0x0378,                                   // Cn unassigned
        };
        for (int cp : samples) {
            var c = valid();
            bene(c).put("name", "Jane" + new String(Character.toChars(cp)) + "Roe");
            refused(c, "name");
        }
        var plain = valid();
        bene(plain).put("name", "Jane  Roe");
        assertEquals(true, CreditorBinding.bindingBytes("bank-a", "pmt_1", "SG_SWIFT_OUT", plain).length > 0, "two spaces inside stay as typed");
    }

    @Test
    void anInteriorRunOfSpacesIsKeptAsTyped() throws Exception {
        Key k = key("k1");
        var two = valid();
        bene(two).put("name", "A  B");
        var one = valid();
        bene(one).put("name", "A B");
        assertNotEquals(CreditorBinding.ref(k, "bank-a", "pmt_1", "SG_SWIFT_OUT", two), CreditorBinding.ref(k, "bank-a", "pmt_1", "SG_SWIFT_OUT", one));
    }

    @Test
    void anAmountIsAPositiveWholeNumberOfMinorUnits() {
        for (Object bad : new Object[] {0L, -5L, 1.5d, "100000", new java.math.BigDecimal("10")}) {
            var c = valid();
            ((Map<String, Object>) c.get("creditAmount")).put("amountMinor", bad);
            refused(c, "amountMinor");
        }
    }

    @Test
    void whatTheBindingNeedsIsRequired() {
        for (String missing : new String[] {"country", "quoteId", "beneficiary", "creditAmount"}) {
            var c = valid();
            c.remove(missing);
            refused(c, missing);
        }
        var noCurrency = valid();
        ((Map<String, Object>) noCurrency.get("creditAmount")).remove("currency");
        refused(noCurrency, "currency");
    }

    @Test
    void theTenantThePaymentAndTheTypeMustLookLikeThemselves() {
        var c = valid();
        assertThrows(CreditorBinding.Invalid.class, () -> CreditorBinding.bindingBytes("bank a\n", "pmt_1", "SG_SWIFT_OUT", c));
        assertThrows(CreditorBinding.Invalid.class, () -> CreditorBinding.bindingBytes("bank-a", "pmt\n1", "SG_SWIFT_OUT", c));
        assertThrows(CreditorBinding.Invalid.class, () -> CreditorBinding.bindingBytes("bank-a", "pmt_1", "sg_swift_out", c));
    }

    @Test
    void normaliseMakesNfcTrimsSpacesAndRefusesALoneSurrogate() {
        assertEquals("Zoë", CreditorBinding.normalise("name", "  Zoë "));
        assertEquals(null, CreditorBinding.normalise("name", "   "));
        assertEquals("A  B", CreditorBinding.normalise("name", "A  B"));
        assertThrows(CreditorBinding.Invalid.class, () -> CreditorBinding.normalise("name", "ab\udc00"));
        assertEquals("😀", CreditorBinding.normalise("name", "😀"), "a pair is fine here; the class check refuses it elsewhere if needed");
    }

    // ---- generator ------------------------------------------------------------------------------------------------

    private static final String ALPHA = "abcdefghijklmnopqrstuvwxyzABCDEFGHIJKLMNOPQRSTUVWXYZ0123456789";

    private static String word(Random r, int min, int max) {
        int n = min + r.nextInt(max - min + 1);
        StringBuilder sb = new StringBuilder();
        for (int i = 0; i < n; i++) {
            sb.append(ALPHA.charAt(r.nextInt(ALPHA.length())));
        }
        return sb.toString();
    }

    private static Map<String, Object> randomCreditor(Random r) {
        Map<String, Object> bene = new LinkedHashMap<>();
        bene.put("name", word(r, 2, 8) + " " + word(r, 2, 8));
        bene.put("accountNumber", word(r, 8, 17));
        if (r.nextBoolean()) {
            bene.put("address", new LinkedHashMap<>(Map.of("townName", word(r, 3, 9), "country", "US")));
        }
        Map<String, Object> c = new LinkedHashMap<>();
        c.put("country", "US");
        c.put("beneficiary", bene);
        c.put("bank", new LinkedHashMap<>(Map.of("bic", "CHASUS33", "localClearingCode", word(r, 9, 9))));
        c.put("quoteId", "fxq_" + word(r, 10, 20));
        c.put("creditAmount", new LinkedHashMap<>(Map.of("currency", "USD", "amountMinor", 1L + r.nextInt(1_000_000))));
        c.put("chargeBearer", "SHAR");
        return c;
    }

    @SuppressWarnings("unchecked")
    private static Map<String, Object> deepCopy(Map<String, Object> in) {
        Map<String, Object> out = new LinkedHashMap<>();
        in.forEach((k, v) -> out.put(k, v instanceof Map<?, ?> m ? deepCopy((Map<String, Object>) m) : v));
        return out;
    }

    @SuppressWarnings("unchecked")
    private static String mutateOneLeaf(Map<String, Object> m, Random r) {
        Set<String> paths = new HashSet<>();
        leaves("", m, paths);
        String[] all = paths.stream().sorted().toArray(String[]::new);
        String path = all[r.nextInt(all.length)];
        Map<String, Object> at = m;
        String[] parts = path.split("\\.");
        for (int i = 0; i < parts.length - 1; i++) {
            at = (Map<String, Object>) at.get(parts[i]);
        }
        String leaf = parts[parts.length - 1];
        Object old = at.get(leaf);
        at.put(leaf, old instanceof Long n ? (Object) (n + 1) : old + "x");
        return path;
    }

    @SuppressWarnings("unchecked")
    private static void leaves(String prefix, Map<String, Object> m, Set<String> out) {
        m.forEach((k, v) -> {
            if (v instanceof Map<?, ?> nested) {
                leaves(prefix + k + ".", (Map<String, Object>) nested, out);
            } else {
                out.add(prefix + k);
            }
        });
    }
}
