package com.horus.bap.payments.contract;

import static org.assertj.core.api.Assertions.assertThat;

import com.horus.bap.commons.money.Money;
import java.io.IOException;
import java.io.InputStream;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.TreeMap;
import java.util.regex.Matcher;
import java.util.regex.Pattern;
import org.junit.jupiter.api.Test;
import org.yaml.snakeyaml.Yaml;

/**
 * The two deployables share no code, so this test is the link between them: every payment type that the orchestrator's
 * {@code pay-step-up} rule set steps up from an amount must have a {@code signature-required-from} floor in payments at or below
 * that amount, in the same currency. Without it an override of the floor could loosen the control unnoticed.
 */
class StepUpFloorContractTest {

    private static final Path RULES = Path.of("process/payment-process/src/main/resources/rules/pay-step-up.yaml");
    private static final Pattern AMOUNT = Pattern.compile("^>=\\s*([0-9]+(?:\\.[0-9]+)?)\\s+([A-Z]{3})$");
    private static final Pattern TYPES = Pattern.compile("'([A-Z0-9_]+)'");

    @Test
    void everyStepUpAmountThresholdHasAFloorAtOrBelowIt() throws IOException {
        Map<String, Money> thresholds = ruleThresholds();
        Map<String, Money> floors = paymentFloors();

        assertThat(thresholds).as("pay-step-up amount thresholds found").isNotEmpty();
        List<String> findings = new ArrayList<>();
        thresholds.forEach((type, threshold) -> {
            Money floor = floors.get(type);
            if (floor == null) {
                findings.add(type + ": no signature-required-from, pay-step-up steps up from " + threshold);
            } else if (!floor.currency().equals(threshold.currency())) {
                findings.add(type + ": floor " + floor + " is in another currency than threshold " + threshold);
            } else if (floor.compareTo(threshold) > 0) {
                findings.add(type + ": floor " + floor + " is above pay-step-up threshold " + threshold);
            }
        });
        assertThat(findings).as("payments floors against pay-step-up").isEmpty();
    }

    /** The lowest amount threshold per payment type over all rules of the rule set. */
    @SuppressWarnings("unchecked")
    private static Map<String, Money> ruleThresholds() throws IOException {
        Map<String, Object> doc;
        try (InputStream in = Files.newInputStream(repoRoot().resolve(RULES))) {
            doc = new Yaml().load(in);
        }
        Map<String, Money> out = new TreeMap<>();
        for (Map<String, Object> rule : (List<Map<String, Object>>) doc.get("rules")) {
            Map<String, Object> when = (Map<String, Object>) rule.get("when");
            Object amount = when.get("amount");
            Object types = when.get("paymentType");
            // A catch-all row ("not in [...]") names the types it excludes, not the types it covers.
            if (amount == null || types == null || types.toString().trim().startsWith("not in")) {
                continue;
            }
            Matcher a = AMOUNT.matcher(amount.toString().trim());
            if (!a.matches()) {
                throw new AssertionError("Unrecognised amount condition in " + rule.get("id") + ": " + amount);
            }
            Money threshold = Money.of(a.group(2), a.group(1));
            Matcher t = TYPES.matcher(types.toString());
            while (t.find()) {
                out.merge(t.group(1), threshold, (x, y) -> x.currency().equals(y.currency()) && y.compareTo(x) < 0 ? y : x);
            }
        }
        return out;
    }

    @SuppressWarnings("unchecked")
    private static Map<String, Money> paymentFloors() throws IOException {
        Map<String, Object> doc;
        try (InputStream in = Files.newInputStream(repoRoot().resolve("services/payments/src/main/resources/application.yml"))) {
            doc = new Yaml().load(in);
        }
        Map<String, Object> types = (Map<String, Object>) ((Map<String, Object>) ((Map<String, Object>) doc.get("payments")).get("v2"))
                .get("payment-types");
        Map<String, Money> out = new TreeMap<>();
        types.forEach((type, cfg) -> {
            Object floor = ((Map<String, Object>) cfg).get("signature-required-from");
            if (floor != null) {
                String[] parts = floor.toString().trim().split(" ");
                out.put(type, Money.of(parts[1], parts[0]));
            }
        });
        return out;
    }

    private static Path repoRoot() {
        Path p = Path.of("").toAbsolutePath();
        while (p != null && !Files.exists(p.resolve(RULES))) {
            p = p.getParent();
        }
        if (p == null) {
            throw new AssertionError("Repository root with " + RULES + " not found above " + Path.of("").toAbsolutePath());
        }
        return p;
    }
}
