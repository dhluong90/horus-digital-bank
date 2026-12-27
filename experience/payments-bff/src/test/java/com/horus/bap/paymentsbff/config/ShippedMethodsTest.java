package com.horus.bap.paymentsbff.config;

import static org.assertj.core.api.Assertions.assertThat;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.stream.Collectors;
import java.util.stream.Stream;
import org.junit.jupiter.api.Test;
import org.yaml.snakeyaml.Yaml;

/**
 * The shipped list of ways to pay ({@code payments-bff.methods.channel-types}) against the types the bank really offers (#680): the bank
 * profiles and the list the payments service answers with. A type with no line here never reaches the Pay page, and nothing else says so.
 */
class ShippedMethodsTest {

    private static final Path PROFILES = Path.of("../../profiles");
    private static final Path PAYMENTS = Path.of("../../services/payments/src/main/resources/application.yml");

    /** Types left out of the list on purpose, each with the reason. A line that is no longer true fails the test too. */
    private static final Map<String, String> LEFT_OUT = Map.of(
            "INTERNAL_TRANSFER", "offered as OWN_TRANSFER, the name the app uses for it",
            "SG_INTERNAL_OWN", "offered as OWN_TRANSFER: the profile's name for the same payment",
            "SG_INTERNAL_THIRD_PARTY", "no order uses it (payments.kill-switch.not-sent)",
            "SG_FAST", "offered as SG_FAST_ACCOUNT: an older name of the same payment",
            "SG_BILL", "bills have their own list, GET /v1/payments/billers, and their own row",
            "BILL_PAYMENT", "an older name of SG_BILL");

    @SuppressWarnings("unchecked")
    private static Map<String, Object> at(Path file, String... keys) throws IOException {
        try (var in = Files.newBufferedReader(file)) {
            Map<String, Object> node = (Map<String, Object>) new Yaml().loadAll(in).iterator().next();
            for (String key : keys) {
                node = (Map<String, Object>) node.get(key);
            }
            return node;
        }
    }

    /** The payment types behind the shipped list. */
    private static Set<String> listed() throws IOException {
        return at(Path.of("src/main/resources/application.yml"), "payments-bff", "methods", "channel-types").values().stream()
                .map(String::valueOf).collect(Collectors.toSet());
    }

    private static Set<String> knownToPayments() throws IOException {
        return at(PAYMENTS, "payments", "v2", "payment-types").keySet();
    }

    /** Every outgoing type of every bank profile and every type payments answers with, each with the file that offers it. */
    private static Map<String, String> offered() throws IOException {
        Map<String, String> out = new LinkedHashMap<>();
        List<Path> profiles;
        try (Stream<Path> dirs = Files.list(PROFILES)) {
            profiles = dirs.map(d -> d.resolve("profile.yaml")).filter(Files::isRegularFile).sorted().toList();
        }
        for (Path profile : profiles) {
            at(profile, "paymentTypes").forEach((type, v) -> {
                if (!"INBOUND".equals(((Map<?, ?>) v).get("direction"))) {
                    out.putIfAbsent(type, profile.toString());
                }
            });
        }
        knownToPayments().forEach(type -> out.putIfAbsent(type, PAYMENTS.toString()));
        return out;
    }

    @Test
    void everyTypeTheBankOffersIsInTheShippedListOrLeftOutForAReason() throws IOException {
        Map<String, String> missing = offered();
        assertThat(missing).as("types compared; the test must not pass by finding nothing").hasSizeGreaterThan(8);

        missing.keySet().removeAll(listed());
        missing.keySet().removeAll(LEFT_OUT.keySet());

        assertThat(missing).as("offered by the bank but not in payments-bff.methods.channel-types, so the Pay page cannot show it").isEmpty();
    }

    @Test
    void aTypeLeftOutOnPurposeIsStillOfferedByTheBankAndNotListed() throws IOException {
        assertThat(offered()).containsKeys(LEFT_OUT.keySet().toArray(String[]::new));
        assertThat(listed()).doesNotContainAnyElementsOf(LEFT_OUT.keySet());
    }

    @Test
    void everyListedTypeIsOnePaymentsAnswersForElseItWouldNeverBeAvailable() throws IOException {
        assertThat(knownToPayments()).containsAll(listed());
    }

    /** #681: the app shows direct debits when this service says so, and this service must say what the bank profile says. */
    @Test
    void directDebitsAreOfferedExactlyWhenTheBankProfileHasThem() throws IOException {
        Object shipped = at(Path.of("src/main/resources/application.yml"), "payments-bff", "methods").get("direct-debits");
        Object profile = at(PROFILES.resolve("bank-a/profile.yaml"), "features").get("directDebits");
        assertThat(shipped).as("payments-bff.methods.direct-debits").isInstanceOf(Boolean.class).isEqualTo(profile);
    }

    /** #682: the app offers for an added type only the proxy kinds the bank profile gives its payment type. */
    @Test
    void anAddedTypeTakesTheProxyKindsOfItsPaymentTypeInTheBankProfile() throws IOException {
        Map<String, Object> methods = at(Path.of("src/main/resources/application.yml"), "payments-bff", "methods");
        Map<String, Object> types = at(PROFILES.resolve("bank-a/profile.yaml"), "paymentTypes");
        List<?> added = (List<?>) methods.get("proxy-types");
        assertThat(added).isNotEmpty();
        for (Object type : added) {
            Object paymentType = ((Map<?, ?>) methods.get("channel-types")).get(type);
            assertThat(((Map<?, ?>) methods.get("proxy-methods")).get(type)).as("payments-bff.methods.proxy-methods." + type)
                    .isEqualTo(((Map<?, ?>) types.get(paymentType)).get("methods"));
        }
    }
}
