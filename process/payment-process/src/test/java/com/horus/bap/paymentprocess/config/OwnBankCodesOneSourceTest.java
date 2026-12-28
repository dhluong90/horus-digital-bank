package com.horus.bap.paymentprocess.config;

import static org.assertj.core.api.Assertions.assertThat;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.stream.Stream;
import org.junit.jupiter.api.Test;
import org.yaml.snakeyaml.Yaml;

/**
 * #744: payments and payment-process must agree on which codes are this bank's, or a typed name could stand for a holder the bank knows. The
 * two share no code, so this test is the link: the profile holds the codes, and every place that sets them for one service sets the same for the other.
 */
class OwnBankCodesOneSourceTest {

    private static final String SETTING = "PAYMENTS_ON_US_BANK_CODES";

    @Test
    void everyBankProfileNamesItsOwnCodes() throws IOException {
        try (Stream<Path> profiles = Files.list(root().resolve("profiles"))) {
            List<Path> files = profiles.map(p -> p.resolve("profile.yaml")).filter(Files::exists).toList();
            assertThat(files).isNotEmpty();
            for (Path f : files) {
                assertThat(at(f, "ownBankCodes") instanceof List<?> codes && !codes.isEmpty()).as("ownBankCodes of " + f).isTrue();
            }
        }
    }

    @Test
    void bothServicesGetTheCodesOfTheProfileInComposeInHelmAndByDefault() throws IOException {
        Path root = root();
        String codes = String.join(",", ((List<?>) at(root.resolve("profiles/bank-a/profile.yaml"), "ownBankCodes")).stream().map(String::valueOf).toList());
        Path compose = root.resolve("deploy/compose.yml");
        Map<String, Object> set = new LinkedHashMap<>();
        set.put("compose payments", at(compose, "services", "payments", "environment", SETTING));
        set.put("compose payment-process", at(compose, "services", "payment-process", "environment", SETTING));
        assertThat(set.values()).as("%s", set).containsOnly("${" + SETTING + ":-" + codes + "}");

        set.clear();
        set.put("helm payments", at(root.resolve("services/payments/deploy/helm/values.yaml"), "env", SETTING));
        set.put("helm payment-process", at(root.resolve("process/payment-process/deploy/helm/values.yaml"), "env", SETTING));
        assertThat(set.values()).as("%s", set).containsOnly(codes);

        set.clear();
        set.put("default payments", at(root.resolve("services/payments/src/main/resources/application.yml"), "payments", "proxy-lookup", "on-us-bank-codes"));
        set.put("default payment-process", at(root.resolve("process/payment-process/src/main/resources/application.yml"), "payment-process", "own-bank", "bank-codes"));
        assertThat(set.values()).as("%s", set).containsOnly("${" + SETTING + ":" + codes + "}");
    }

    private static Object at(Path file, String... keys) throws IOException {
        for (Object document : new Yaml().loadAll(Files.readString(file))) {
            Object value = document;
            for (String key : keys) {
                value = value instanceof Map<?, ?> m ? m.get(key) : null;
            }
            if (value != null) {
                return value;
            }
        }
        return null;
    }

    private static Path root() {
        for (Path p = Path.of("").toAbsolutePath(); p != null; p = p.getParent()) {
            if (Files.exists(p.resolve("profiles/bank-a/profile.yaml"))) {
                return p;
            }
        }
        throw new IllegalStateException("profiles/bank-a/profile.yaml not found");
    }
}
