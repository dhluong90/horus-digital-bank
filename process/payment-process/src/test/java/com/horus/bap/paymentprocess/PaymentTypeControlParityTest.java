package com.horus.bap.paymentprocess;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.fail;

import io.github.dhluong90.bpm.expr.api.Money;
import io.github.dhluong90.bpm.rules.test.RuleSetTest;
import io.github.dhluong90.bpm.rules.test.RuleSetUnderTest;
import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.LinkedHashMap;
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
 * The kill switch of a type is kept under the name its orders are sent under, so payments and the back office must know each type the
 * process sends (#650). An operator block on a type uses the same names.
 */
@RuleSetTest("rules/pay-limits.yaml")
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

    // ---- #641: the names must meet, or a limit has no effect ----

    /** The limitType a rule gives a payment of this type, for a channel of the rule set. */
    private static String limitTypeOf(RuleSetUnderTest limits, String paymentType, String channel) {
        Map<String, Object> in = new LinkedHashMap<>();
        in.put("paymentType", paymentType);
        in.put("channel", channel);
        in.put("segment", "RETAIL");
        in.put("projectedDailyTotal", Money.ofMinor("SGD", 2_000));
        in.put("xbPaynowDailyLimit", Money.ofMinor("SGD", 100_000));
        in.put("swiftOutDailyLimit", Money.ofMinor("SGD", 5_000_000));
        return limits.evaluate(in).output("limitType", String.class);
    }

    /** The other names of a limit type, as the payments service resolves them. */
    @SuppressWarnings("unchecked")
    private static Map<String, String> aliases() throws IOException {
        Map<String, Object> payments = (Map<String, Object>) yaml(ROOT.resolve("services/payments/src/main/resources/application.yml")).get("payments");
        return (Map<String, String>) payments.get("limit-type-aliases");
    }

    private static Set<String> listIn(String file, String pattern) throws IOException {
        Matcher m = Pattern.compile(pattern).matcher(Files.readString(ROOT.resolve(file)));
        assertThat(m.find()).as(pattern + " found in " + file).isTrue();
        return Set.of(m.group(1).replaceAll("['\\s]", "").split(","));
    }

    private static Set<String> ownLimitTypes() throws IOException {
        return listIn("services/payments/src/main/resources/application.yml", "limit-types: \\$\\{[A-Z_]+:([A-Z0-9_,]+)}");
    }

    /** The types the back-office form offers for a bank cap. */
    private static Set<String> backOfficeTypes() throws IOException {
        return listIn("channels/back-office-web/src/config.ts", "paymentTypes: \\[([^\\]]+)]");
    }

    @Test
    void PAR_007_a_limit_set_on_any_offered_type_meets_the_payments_of_that_type(RuleSetUnderTest limits) throws IOException {
        // Given every type a bank cap or an own limit can be set on, and every type a profile pays with
        Set<String> types = new LinkedHashSet<>(backOfficeTypes());
        types.addAll(ownLimitTypes());
        for (String[] t : configuredTypes()) {
            types.add(t[1]);
        }
        List<String> gaps = new ArrayList<>();
        for (String type : types) {
            // When a payment of the type is limited, on every channel the rule set declares
            for (String channel : List.of("PWA", "API", "BRANCH")) {
                String counted = limitTypeOf(limits, type, channel);
                // Then its counter is the one the limit is stored under
                if (!counted.equals(aliases().getOrDefault(type, type))) {
                    gaps.add(type + "/" + channel + " counts under " + counted + ", a limit on it is stored under " + aliases().getOrDefault(type, type));
                }
            }
        }
        assertThat(types).contains("SG_BILL", "BILL_PAYMENT", "SG_INTERNAL_THIRD_PARTY", "SG_INTERNAL_OWN");
        assertThat(gaps).as("types whose limit has no effect").isEmpty();
    }

    @Test
    void PAR_008_every_own_limit_is_reached_by_a_payment_type_a_profile_sends(RuleSetUnderTest limits) throws IOException {
        // Given the limit types the profiles' payments count under
        Set<String> reached = new LinkedHashSet<>();
        for (String[] t : configuredTypes()) {
            reached.add(limitTypeOf(limits, t[1], "PWA"));
        }
        // Then no own limit is offered that no payment can reach
        assertThat(reached).as("limit types reached by the profiles").containsAll(ownLimitTypes());
    }

    /**
     * Rule sets where SG_BILL is left out of the lists that name BILL_PAYMENT on purpose: it takes the catch-all rows, which are as strict or
     * stricter (step-up from the first dollar, fail closed on a screening that gave no answer). Naming it there would loosen a control.
     */
    private static final Set<String> BILLS_TAKE_THE_STRICTER_CATCH_ALL = Set.of("pay-step-up.yaml", "pay-screening.yaml");

    @Test
    void PAR_009_a_rule_that_names_one_name_of_a_bill_names_the_other() throws IOException {
        List<String> gaps = new ArrayList<>();
        int checked = 0;
        for (Path ruleSet : ruleSets()) {
            if (BILLS_TAKE_THE_STRICTER_CATCH_ALL.contains(ruleSet.getFileName().toString())) {
                continue;
            }
            for (Map<String, Object> rule : rules(ruleSet)) {
                Set<String> named = literals(rule.get("when") instanceof Map<?, ?> w ? w.get("paymentType") : null);
                if (named.contains("BILL_PAYMENT") || named.contains("SG_BILL")) {
                    checked++;
                    if (!named.containsAll(Set.of("BILL_PAYMENT", "SG_BILL"))) {
                        gaps.add(ruleSet.getFileName() + " " + rule.get("id"));
                    }
                }
            }
        }
        assertThat(checked).as("rows compared; the test must not pass by finding nothing").isGreaterThanOrEqualTo(4);
        assertThat(gaps).as("rules that treat the two names of a bill differently").isEmpty();
    }

    @Test
    @SuppressWarnings("unchecked")
    void PAR_010_the_payments_service_knows_every_limit_type_the_rules_count_under() throws IOException {
        // Given the counters the limit rules name; UNSUPPORTED is only ever declined
        Set<String> counted = new LinkedHashSet<>();
        for (Map<String, Object> rule : rules(Path.of("src/main/resources/rules/pay-limits.yaml"))) {
            counted.addAll(literals(((Map<String, Object>) rule.get("then")).get("limitType")));
        }
        counted.remove("UNSUPPORTED");
        // Then payments.limit-types is that list: a bank limit can be set on each of them, and on nothing no payment counts under
        Map<String, Object> payments = (Map<String, Object>) yaml(ROOT.resolve("services/payments/src/main/resources/application.yml")).get("payments");
        assertThat((List<String>) payments.get("limit-types")).as("payments.limit-types").containsExactlyInAnyOrderElementsOf(counted);
    }

    @SuppressWarnings("unchecked")
    private static Map<String, Object> under(Map<String, Object> tree, String... path) {
        Map<String, Object> node = tree;
        for (String key : path) {
            node = (Map<String, Object>) node.get(key);
        }
        return node;
    }

    @Test
    @SuppressWarnings("unchecked")
    void PAR_011_a_switch_or_block_can_be_set_on_each_type_the_process_sends_and_on_no_other() throws IOException {
        // Given the types orders are sent under, and the types payments offers a switch for
        Set<String> sent = under(yaml(Path.of("src/main/resources/application.yml")), "payment-process", "payment-types").keySet();
        Map<String, Object> payments = yaml(ROOT.resolve("services/payments/src/main/resources/application.yml"));
        Set<String> offered = new LinkedHashSet<>(under(payments, "payments", "v2", "payment-types").keySet());
        Map<String, Object> killSwitch = under(payments, "payments", "kill-switch");
        offered.removeAll(((Map<String, String>) killSwitch.get("aliases")).keySet());
        offered.removeAll((List<String>) killSwitch.get("not-sent"));
        // Then they are the same: a switch meets the orders it is for, and none is offered that stops nothing
        assertThat(sent).isNotEmpty();
        assertThat(offered).as("types a switch or block can be set on (payments.kill-switch)").containsExactlyInAnyOrderElementsOf(sent);
        // And the contract lets an operator ask for each of them, for both controls
        Map<String, Object> schemas = under(yaml(ROOT.resolve("services/payments/api/openapi.yaml")), "components", "schemas");
        for (String request : List.of("CreateBlockRequest", "ProposeKillSwitchChangeRequest")) {
            assertThat(under(schemas, request, "properties", "paymentType")).as(request + ".paymentType").doesNotContainKeys("$ref", "enum");
        }
    }

    @Test
    void PAR_012_the_back_office_names_each_type_a_switch_or_block_can_be_set_on_in_its_own_words() throws IOException {
        // Given the wording table of the back office
        String words = Files.readString(ROOT.resolve("channels/back-office-web/src/i18n/en.ts"));
        Map<String, String> typeByWord = new LinkedHashMap<>();
        for (String type : under(yaml(Path.of("src/main/resources/application.yml")), "payment-process", "payment-types").keySet()) {
            Matcher m = Pattern.compile("'paymentType\\." + type + "': '([^']+)'").matcher(words);
            // Then each type has a word, and no two types share one, so an operator cannot switch the wrong type
            assertThat(m.find()).as("wording paymentType." + type + " in en.ts").isTrue();
            assertThat(typeByWord.put(m.group(1), type)).as("types that read alike as " + m.group(1)).isNull();
        }
    }
}
