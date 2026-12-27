package com.horus.bap.payments.config;

import static org.assertj.core.api.Assertions.assertThat;

import com.horus.bap.payments.application.service.OverseasPolicy;
import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import org.junit.jupiter.api.Test;
import org.springframework.boot.context.properties.bind.Binder;
import org.springframework.boot.env.YamlPropertySourceLoader;
import org.springframework.core.env.StandardEnvironment;
import org.springframework.core.io.FileSystemResource;
import org.yaml.snakeyaml.Yaml;

/** D-154 (#691): the countries and purposes a customer picks from keep the order of the bank's configuration, and the bank profile says the same. */
class OverseasPurposesTest {

    private static final Path PROFILE = Path.of("../../profiles/bank-a/profile.yaml");

    private static OverseasPolicy shipped() throws IOException {
        var env = new StandardEnvironment();
        new YamlPropertySourceLoader().load("shipped", new FileSystemResource("src/main/resources/application.yml"))
                .forEach(env.getPropertySources()::addLast);
        return Binder.get(env).bind("payments.overseas", OverseasProperties.class).get().policy();
    }

    /** Country to its SWIFT purposes, code and label, in the order they are kept in. */
    private static Map<String, List<String>> purposes(OverseasPolicy policy) {
        Map<String, List<String>> out = new LinkedHashMap<>();
        policy.corridors().forEach((country, c) -> {
            if (c.routes().containsKey("SWIFT")) {
                out.put(country, c.routes().get("SWIFT").purposes().entrySet().stream().map(e -> e.getKey() + " " + e.getValue()).toList());
            }
        });
        return out;
    }

    @Test
    void theCountriesKeepTheConfiguredOrder() throws IOException {
        assertThat(shipped().corridors().keySet()).containsExactly("IN", "MY", "TH", "US", "GB");
    }

    @Test
    void thePurposesKeepTheConfiguredOrderFamilySupportFirstAndOtherLast() throws IOException {
        Map<String, List<String>> offered = purposes(shipped());
        assertThat(offered.get("US")).containsExactly("ALMY Family support", "EDUC Education fees", "GDDS Purchase of goods", "SERV Services",
                "RENT Rent", "SUPP Supplier payment", "SALA Salary", "OTHR Other");
        assertThat(offered.get("GB")).containsExactly("ALMY Family support", "EDUC Education fees", "GDDS Purchase of goods", "SERV Services",
                "RENT Rent", "TAXS Tax payment", "LOAN Loan repayment", "SUPP Supplier payment", "OTHR Other");
        assertThat(offered.get("IN")).containsExactly("ALMY Family support", "EDUC Education fees", "MDCS Medical treatment",
                "GDDS Purchase of goods", "CHAR Charity or donation", "OTHR Other");
    }

    @Test
    @SuppressWarnings("unchecked")
    void theBankProfileListsTheSamePurposesInTheSameOrder() throws IOException {
        Map<String, List<String>> profile = new LinkedHashMap<>();
        try (var in = Files.newBufferedReader(PROFILE)) {
            Map<String, Object> root = (Map<String, Object>) new Yaml().loadAll(in).iterator().next();
            ((Map<String, Map<String, Object>>) root.get("corridors")).forEach((country, c) -> {
                var swift = ((Map<String, Map<String, Object>>) c.get("routes")).get("SWIFT");
                if (swift != null) {
                    profile.put(country, ((Map<String, String>) swift.get("purposes")).entrySet().stream()
                            .map(e -> e.getKey() + " " + e.getValue()).toList());
                }
            });
        }
        assertThat(profile).isNotEmpty().isEqualTo(purposes(shipped()));
    }
}
