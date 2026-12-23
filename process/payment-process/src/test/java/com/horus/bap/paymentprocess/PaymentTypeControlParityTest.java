package com.horus.bap.paymentprocess;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.fail;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.regex.Matcher;
import java.util.regex.Pattern;
import java.util.stream.Stream;
import org.junit.jupiter.api.Test;
import org.yaml.snakeyaml.Yaml;

/**
 * #340, An's review of PR 534: a payment type added to a bank profile must not slip past a money control because a rule list
 * names its sibling and not it. Every payment type of every profile in {@code profiles/} that is paid to a proxy must be named by
 * every control rule set (eligibility, account validation, cooling-off, limits, step-up, screening, scam rules, notification,
 * duplicate check, payee confirmation) wherever {@code SG_P2P}, the reference proxy type, is named, and by the customer self-limit
 * list. A type of another kind must be one of the types known below, so a new kind has to be classified here on purpose.
 * The kill switch is keyed by the type text in its table (V27) and carries no list, so it needs no entry.
 */
class PaymentTypeControlParityTest {

    private static final String REFERENCE = "SG_P2P";
    /** Outgoing types that are not paid to a proxy; each is controlled by its own rows. A type not listed here fails the test. */
    private static final Set<String> KNOWN_NON_PROXY = Set.of(
            "SG_INTERNAL_OWN", "SG_INTERNAL_THIRD_PARTY", "SG_FAST_ACCOUNT", "SG_BILL", "SG_XB_PAYNOW", "SG_SWIFT_OUT");
    private static final Path ROOT = Path.of("../..");
    private static final Pattern LITERAL = Pattern.compile("'([A-Z0-9_]+)'");

    @SuppressWarnings("unchecked")
    private static Map<String, Object> yaml(Path p) throws IOException {
        try (var in = Files.newBufferedReader(p)) {
            return (Map<String, Object>) new Yaml().load(in);
        }
    }

    /** Every outgoing payment type of every bank profile with the profile it comes from. */
    @SuppressWarnings("unchecked")
    private static List<String[]> configuredTypes() throws IOException {
        List<String[]> out = new ArrayList<>();
        try (Stream<Path> dirs = Files.list(ROOT.resolve("profiles"))) {
            for (Path dir : (Iterable<Path>) dirs::iterator) {
                Path profile = dir.resolve("profile.yaml");
                if (!Files.isRegularFile(profile)) {
                    continue;
                }
                Map<String, Object> types = (Map<String, Object>) yaml(profile).get("paymentTypes");
                for (var e : types.entrySet()) {
                    Map<String, Object> t = (Map<String, Object>) e.getValue();
                    if (!"INBOUND".equals(t.get("direction"))) {
                        boolean proxy = t.get("creditorKinds") instanceof List<?> k && k.contains("PROXY");
                        out.add(new String[] {dir.getFileName().toString(), e.getKey(), proxy ? "PROXY" : "OTHER"});
                    }
                }
            }
        }
        return out;
    }

    private static Set<String> literals(Object condition) {
        Set<String> set = new LinkedHashSet<>();
        Matcher m = LITERAL.matcher(String.valueOf(condition));
        while (m.find()) {
            set.add(m.group(1));
        }
        return set;
    }

    @SuppressWarnings("unchecked")
    private static List<Map<String, Object>> rules(Path ruleSet) throws IOException {
        return (List<Map<String, Object>>) yaml(ruleSet).get("rules");
    }

    private static List<Path> ruleSets() throws IOException {
        try (Stream<Path> files = Files.list(Path.of("src/main/resources/rules"))) {
            return files.filter(f -> f.getFileName().toString().startsWith("pay-") && f.toString().endsWith(".yaml")).sorted().toList();
        }
    }

    @Test
    void PAR_001_every_configured_type_is_classified_so_a_new_kind_cannot_be_forgotten() throws IOException {
        // Given every outgoing type of every profile
        List<String> unclassified = new ArrayList<>();
        for (String[] t : configuredTypes()) {
            // When it is neither paid to a proxy nor a known other type
            if ("OTHER".equals(t[2]) && !KNOWN_NON_PROXY.contains(t[1])) {
                unclassified.add(t[0] + ":" + t[1]);
            }
        }
        // Then the build fails until the type is classified and its controls are chosen
        assertThat(unclassified).as("payment types with no control classification").isEmpty();
    }

    @Test
    void PAR_002_every_rule_list_that_names_sg_p2p_names_every_proxy_type_of_every_profile() throws IOException {
        // Given the proxy types of all profiles and every pay-* rule set
        List<String> gaps = new ArrayList<>();
        int checked = 0;
        for (String[] t : configuredTypes()) {
            if (!"PROXY".equals(t[2]) || REFERENCE.equals(t[1])) {
                continue;
            }
            for (Path ruleSet : ruleSets()) {
                for (Map<String, Object> rule : rules(ruleSet)) {
                    Object when = rule.get("when") instanceof Map<?, ?> w ? w.get("paymentType") : null;
                    // When a rule names the reference type
                    if (when != null && literals(when).contains(REFERENCE)) {
                        checked++;
                        // Then it must name this type too, in the same list
                        if (!literals(when).contains(t[1]) && !String.valueOf(when).startsWith("== ")) {
                            gaps.add(ruleSet.getFileName() + " " + rule.get("id") + " omits " + t[1] + " (profile " + t[0] + ")");
                        }
                    }
                }
            }
        }
        assertThat(checked).as("rows compared; the test must not pass by finding nothing").isGreaterThan(10);
        assertThat(gaps).as("control rows that skip a configured payment type").isEmpty();
    }

    @Test
    void PAR_003_every_proxy_type_has_its_own_limit_row_and_no_row_hands_it_the_default() throws IOException {
        // Given the limits rule set
        List<Map<String, Object>> rows = rules(Path.of("src/main/resources/rules/pay-limits.yaml"));
        for (String[] t : configuredTypes()) {
            if (!"PROXY".equals(t[2])) {
                continue;
            }
            // When looking for a row that names the type
            boolean named = rows.stream().anyMatch(r -> r.get("when") instanceof Map<?, ?> w && w.get("paymentType") != null
                    && literals(w.get("paymentType")).contains(t[1]));
            // Then the type has a limit of its own, not only LIM-DEFAULT
            if (!named) {
                fail("pay-limits has no row for " + t[1] + " (profile " + t[0] + ")");
            }
        }
    }

    @Test
    void PAR_004_the_customer_self_limit_list_names_every_proxy_type() throws IOException {
        // Given the default list of customer-limits.limit-types of payments
        String text = Files.readString(ROOT.resolve("services/payments/src/main/resources/application.yml"));
        Matcher m = Pattern.compile("limit-types: \\$\\{[A-Z_]+:([A-Z0-9_,]+)}").matcher(text);
        assertThat(m.find()).as("limit-types default found").isTrue();
        Set<String> listed = Set.of(m.group(1).split(","));
        String javaDefault = Files.readString(ROOT.resolve("services/payments/src/main/java/com/horus/bap/payments/config/CustomerLimitProperties.java"));
        for (String[] t : configuredTypes()) {
            // When the type is paid to a proxy
            if ("PROXY".equals(t[2])) {
                // Then a customer can lower its limit, in the file and in the built-in default
                assertThat(listed).as("limit-types of application.yml").contains(t[1]);
                assertThat(javaDefault).as("CustomerLimitProperties default").contains("\"" + t[1] + "\"");
            }
        }
    }

    @Test
    void PAR_005_the_rule_sets_that_have_no_type_condition_apply_to_every_type() throws IOException {
        // Given the scam rule sets, which carry no paymentType input and so cannot skip a type
        for (String name : List.of("pay-scam-signals.yaml", "pay-scam-outcome.yaml")) {
            for (Map<String, Object> rule : rules(Path.of("src/main/resources/rules/" + name))) {
                // When any row conditions on the payment type
                Object when = rule.get("when") instanceof Map<?, ?> w ? w.get("paymentType") : null;
                // Then it would need the parity of PAR_002; none does today
                assertThat(when).as(name + " " + rule.get("id")).isNull();
            }
        }
    }

    @Test
    void PAR_006_every_configured_type_is_in_the_declared_set_of_the_limits() throws IOException {
        // Given the row that declines a payment type outside the declared set (#309)
        Object declared = rules(Path.of("src/main/resources/rules/pay-limits.yaml")).stream()
                .filter(r -> "LIM-UNKNOWN-TYPE".equals(r.get("id")))
                .map(r -> ((Map<?, ?>) r.get("when")).get("paymentType")).findFirst().orElseThrow();
        List<String> missing = new ArrayList<>();
        for (String[] t : configuredTypes()) {
            // When a profile runs a type the row does not list
            if (!literals(declared).contains(t[1])) {
                missing.add(t[0] + ":" + t[1]);
            }
        }
        // Then the type would be declined by its limit; the build fails until the type is declared
        assertThat(missing).as("configured payment types missing from LIM-UNKNOWN-TYPE").isEmpty();
    }
}
