package com.horus.bap.paymentprocess.domain.model;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import com.horus.bap.commons.binding.CreditorBinding;
import com.horus.bap.commons.binding.FileCreditorKeys;
import com.horus.bap.commons.money.Money;
import com.horus.bap.paymentprocess.adapter.out.binding.KeyedCreditorBinder;
import java.io.IOException;
import java.io.InputStream;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.LinkedHashMap;
import java.util.Map;
import java.util.Properties;
import org.junit.jupiter.api.Test;

/**
 * ADR-0014: the golden vectors give the same references here as in common-binding and payments, and what the customer types is turned
 * into the one stored form before it is hashed. The keys are TEST KEYS ONLY (see the fixture header).
 */
class CreditorDigestGoldenTest {

    private static final Path VECTORS = Path.of("src/test/resources/binding/creditor-golden-vectors.properties");
    private static final Path KEYS = Path.of("src/test/resources/binding/creditor-keys-test.properties");

    private static Properties vectors() throws IOException {
        Properties p = new Properties();
        try (InputStream in = Files.newInputStream(VECTORS)) {
            p.load(in);
        }
        return p;
    }

    private static Map<String, String> flat(Properties p, String prefix) {
        Map<String, String> out = new LinkedHashMap<>();
        p.stringPropertyNames().stream().sorted().filter(k -> k.startsWith(prefix)).forEach(k -> out.put(k.substring(prefix.length()), p.getProperty(k)));
        return out;
    }

    @SuppressWarnings("unchecked")
    private static Map<String, Object> nested(Map<String, String> flat, String root) {
        Map<String, Object> out = new LinkedHashMap<>();
        flat.forEach((k, v) -> {
            if (root.isEmpty() || k.startsWith(root + ".")) {
                String[] path = (root.isEmpty() ? k : k.substring(root.length() + 1)).split("\\.");
                Map<String, Object> at = out;
                for (int i = 0; i < path.length - 1; i++) {
                    at = (Map<String, Object>) at.computeIfAbsent(path[i], x -> new LinkedHashMap<String, Object>());
                }
                at.put(path[path.length - 1], v);
            }
        });
        return out;
    }

    /** The creditor the customer would type for a vector, put through the same constructor accept uses. */
    @SuppressWarnings("unchecked")
    private static OverseasCreditor typed(Properties p, String vector, Map<String, String> overrides) {
        Map<String, String> f = flat(p, vector + ".creditor.");
        f.putAll(overrides);
        Map<String, Object> tree = nested(f, "");
        Map<String, Object> beneficiary = (Map<String, Object>) tree.get("beneficiary");
        OverseasCreditor c = OverseasCreditor.of((String) tree.get("country"), beneficiary, (Map<String, Object>) tree.get("bank"),
                (String) tree.get("quoteId"), Money.ofMinor(((Map<String, String>) tree.get("creditAmount")).get("currency"),
                        Long.parseLong(((Map<String, String>) tree.get("creditAmount")).get("amountMinor"))),
                (String) tree.get("chargeBearer"), (String) tree.get("purposeCode"), null);
        // A PayNow link has no typed name: accept puts in the one of its name check before the digest is made (#744).
        return c.proxyLookupId() == null ? c : c.withBeneficiaryName((String) beneficiary.get("name"));
    }

    private static String ref(Properties p, String vector, String kid, OverseasCreditor c) {
        var key = new FileCreditorKeys(KEYS).find("bank-a", kid).orElseThrow();
        return CreditorBinding.ref(key, p.getProperty(vector + ".tenantId"), p.getProperty(vector + ".paymentId"),
                p.getProperty(p.getProperty(vector + ".sameAs", vector) + ".type"), c.boundFields());
    }

    @Test
    void OVS_338_theThreeGoldenVectorsGiveTheSameReferencesAsInPaymentsAndTheLibrary() throws IOException {
        Properties p = vectors();
        for (String v : new String[] {"v1", "v2", "v3"}) {
            assertThat(ref(p, v, "k1", typed(p, v, Map.of()))).as(v).isEqualTo(p.getProperty(v + ".expected"));
        }
    }

    @Test
    void OVS_338_theSameBeneficiaryOnAnotherPaymentGivesAnotherDigest() throws IOException {
        Properties p = vectors();
        assertThat(ref(p, "v4", "k1", typed(p, "v1", Map.of()))).isEqualTo(p.getProperty("v4.expected"))
                .isNotEqualTo(p.getProperty("v1.expected"));
    }

    @Test
    void OVS_338_aDecomposedNameGivesTheDigestOfTheComposedName() throws IOException {
        Properties p = vectors();
        OverseasCreditor c = typed(p, "v3", Map.of("beneficiary.name", p.getProperty("v3.decomposed.name")));
        assertThat(c.beneficiaryName()).isEqualTo("Zoë Müller");
        assertThat(ref(p, "v3", "k1", c)).isEqualTo(p.getProperty("v3.expected"));
    }

    @Test
    void OVS_338_theFixturesAreTheSameBytesAsThoseOfPayments() throws IOException {
        for (String name : new String[] {"creditor-golden-vectors.properties", "creditor-keys-test.properties"}) {
            Path mine = Path.of("src/test/resources/binding", name);
            Path theirs = Path.of("../../services/payments/src/test/resources/binding", name);
            Path library = Path.of("../../libs/horus-commons/common-binding/src/test/resources/binding", name);
            assertThat(Files.readAllBytes(mine)).as(name + " in payments").isEqualTo(Files.readAllBytes(theirs));
            assertThat(Files.readAllBytes(mine)).as(name + " in common-binding").isEqualTo(Files.readAllBytes(library));
        }
    }

    // ---- what is refused at accept ---------------------------------------------------------------------------------

    private static OverseasCreditor withName(String name) {
        return OverseasCreditor.of("US", Map.of("name", name, "accountNumber", "483920115577"), Map.of("bic", "CHASUS33"), "fxq_1",
                Money.ofMinor("USD", 100_000), "SHAR", "FAMI", null);
    }

    private static OverseasCreditor withAddressLine(String line) {
        return OverseasCreditor.of("US", Map.of("name", "Jane Roe", "accountNumber", "483920115577", "address", Map.of("streetName", line)),
                Map.of("bic", "CHASUS33"), "fxq_1", Money.ofMinor("USD", 100_000), "SHAR", "FAMI", null);
    }

    @Test
    void OVS_338_everyInvisibleOrLookAlikeClassIsRefusedInAFreeTextLine() {
        int[] oneOfEach = {0x0007, 0x200B, 0x200C, 0x200D, 0x2060, 0xFEFF, 0x202A, 0x202E, 0x2066, 0x2069, 0x00A0, 0x2003, 0x3000, 0x2028, 0x0378};
        for (int cp : oneOfEach) {
            String line = "Wacker" + new String(Character.toChars(cp)) + "Drive";
            assertThatThrownBy(() -> withAddressLine(line)).as("U+%04X", cp).isInstanceOf(OverseasCreditor.Invalid.class);
        }
        assertThat(withAddressLine("Wacker Drive").beneficiary()).isNotNull();
    }

    @Test
    void OVS_338_aLoneSurrogateIsRefusedRatherThanReplacedByTheEncoder() {
        assertThatThrownBy(() -> withAddressLine("Wacker\ud800Drive")).isInstanceOf(OverseasCreditor.Invalid.class);
        assertThatThrownBy(() -> withName("Jane\udc00 Roe")).isInstanceOf(OverseasCreditor.Invalid.class);
    }

    @Test
    void OVS_338_aFieldThatIsNotBoundIsRefusedNotIgnored() {
        assertThatThrownBy(() -> OverseasCreditor.of("US", Map.of("name", "Jane Roe", "nickname", "JR"), Map.of(), "fxq_1",
                Money.ofMinor("USD", 100_000), "SHAR", "FAMI", null)).isInstanceOf(OverseasCreditor.Invalid.class);
        assertThatThrownBy(() -> OverseasCreditor.of("US", Map.of("name", "Jane Roe"), Map.of("branch", "Main"), "fxq_1",
                Money.ofMinor("USD", 100_000), "SHAR", "FAMI", null)).isInstanceOf(OverseasCreditor.Invalid.class);
    }

    @Test
    void OVS_338_interiorSpacesAreKeptAsTypedAndSpacesAtBothEndsAreRemoved() {
        assertThat(withName("  A  B  ").beneficiaryName()).isEqualTo("A  B");
        assertThat(withName("A  B").boundFields()).isNotEqualTo(withName("A B").boundFields());
    }

    // ---- the binder ------------------------------------------------------------------------------------------------

    @Test
    void OVS_338_withNoKeyTheDigestCannotBeMadeAndThereIsNoFallback() throws IOException {
        var binder = new KeyedCreditorBinder(com.horus.bap.commons.binding.CreditorKeys.none());
        assertThatThrownBy(() -> binder.bind("bank-a", "pmt_1", "SG_SWIFT_OUT", typed(vectors(), "v1", Map.of())))
                .isInstanceOf(com.horus.bap.paymentprocess.application.port.out.DownstreamUnavailableException.class);
        assertThatThrownBy(() -> new KeyedCreditorBinder(new FileCreditorKeys(KEYS)).bind("bank-z", "pmt_1", "SG_SWIFT_OUT", typed(vectors(), "v1", Map.of())))
                .as("a tenant with no key").isInstanceOf(com.horus.bap.paymentprocess.application.port.out.DownstreamUnavailableException.class);
    }
}
