package com.horus.bap.payments.contract;

import static org.assertj.core.api.Assertions.assertThat;

import java.io.IOException;
import java.io.InputStream;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.TreeMap;
import org.junit.jupiter.api.Test;
import org.yaml.snakeyaml.Yaml;

/**
 * #695: the PayNow kinds a payment type takes are set in payments ({@code payments.v2.payment-types.<type>.proxy-methods}) and in the
 * bank profile ({@code methods} of the type). The two share no code, so this test is the link: a type that takes PayNow in the profile
 * must list exactly the same kinds in payments, and a type that does not must list none.
 */
class ProxyKindsMatchProfileTest {

    private static final Set<String> KINDS = Set.of("PAYNOW_MOBILE", "PAYNOW_NRIC", "PAYNOW_UEN", "SGQR");
    private static final Path PROFILE = Path.of("profiles/bank-a/profile.yaml");

    @Test
    @SuppressWarnings("unchecked")
    void everyPaymentTypeTakesTheSamePayNowKindsAsTheBankProfile() throws IOException {
        Path root = repoRoot();
        Map<String, Object> profileTypes = (Map<String, Object>) load(root.resolve(PROFILE)).get("paymentTypes");
        Map<String, Object> shipped = (Map<String, Object>) ((Map<String, Object>) ((Map<String, Object>) load(
                root.resolve("services/payments/src/main/resources/application.yml")).get("payments")).get("v2")).get("payment-types");

        Map<String, List<String>> fromProfile = new TreeMap<>();
        profileTypes.forEach((type, cfg) -> {
            List<String> methods = (List<String>) ((Map<String, Object>) cfg).get("methods");
            List<String> kinds = methods == null ? List.of() : methods.stream().filter(KINDS::contains).toList();
            if (!kinds.isEmpty()) {
                fromProfile.put(type, kinds);
            }
        });
        Map<String, List<String>> fromService = new TreeMap<>();
        shipped.forEach((type, cfg) -> {
            Object kinds = ((Map<String, Object>) cfg).get("proxy-methods");
            if (kinds != null) {
                fromService.put(type, (List<String>) kinds);
            }
        });

        assertThat(fromProfile).as("payment types that take PayNow in the bank profile").containsKey("SG_FAMILY_ALLOWANCE");
        List<String> findings = new ArrayList<>();
        fromProfile.forEach((type, kinds) -> {
            if (!kinds.equals(fromService.get(type))) {
                findings.add(type + ": profile methods " + kinds + ", payments proxy-methods " + fromService.get(type));
            }
        });
        fromService.forEach((type, kinds) -> {
            if (!fromProfile.containsKey(type)) {
                findings.add(type + ": payments proxy-methods " + kinds + ", the profile gives it no PayNow method");
            }
        });
        assertThat(findings).as("payments against the bank profile").isEmpty();
    }

    private static Map<String, Object> load(Path file) throws IOException {
        try (InputStream in = Files.newInputStream(file)) {
            return new Yaml().load(in);
        }
    }

    private static Path repoRoot() {
        Path p = Path.of("").toAbsolutePath();
        while (p != null && !Files.exists(p.resolve(PROFILE))) {
            p = p.getParent();
        }
        if (p == null) {
            throw new AssertionError("Repository root with " + PROFILE + " not found above " + Path.of("").toAbsolutePath());
        }
        return p;
    }
}
