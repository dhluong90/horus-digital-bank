package com.horus.bap.commons.archrules;

import static com.tngtech.archunit.lang.syntax.ArchRuleDefinition.noClasses;

import com.tngtech.archunit.core.domain.JavaClasses;
import com.tngtech.archunit.lang.ArchRule;
import java.util.List;

/**
 * Subset of the HEX rules of ADR-0002 that the skeleton can already enforce.
 * HEX-01 domain is framework free; HEX-02 application does not see adapters; HEX-03 inbound adapters never touch
 * outbound adapters; HEX-04 outbound adapters never touch inbound ones; HEX-05 only engine adapters import the engines.
 */
public final class HexagonalRules {

    private HexagonalRules() {
    }

    public static List<ArchRule> all(String basePackage) {
        return List.of(
            noClasses().that().resideInAPackage(basePackage + ".domain..")
                .should().dependOnClassesThat().resideInAnyPackage(
                    "org.springframework..", "jakarta..", "javax..", "com.fasterxml..", "tools.jackson..", "io.github.dhluong90.bpm..")
                .as("HEX-01 domain is framework free")
                .allowEmptyShould(true),
            noClasses().that().resideInAPackage(basePackage + ".application..")
                .should().dependOnClassesThat().resideInAPackage(basePackage + ".adapter..")
                .as("HEX-02 application does not depend on adapters")
                .allowEmptyShould(true),
            noClasses().that().resideInAPackage(basePackage + ".adapter.in..")
                .should().dependOnClassesThat().resideInAPackage(basePackage + ".adapter.out..")
                .as("HEX-03 inbound adapters do not call outbound adapters")
                .allowEmptyShould(true),
            noClasses().that().resideInAPackage(basePackage + ".adapter.out..")
                .should().dependOnClassesThat().resideInAPackage(basePackage + ".adapter.in..")
                .as("HEX-04 outbound adapters do not call inbound adapters")
                .allowEmptyShould(true),
            noClasses().that().resideOutsideOfPackages(
                    basePackage + ".adapter.out.rules..", basePackage + ".adapter.out.process..",
                    basePackage + ".adapter.in.process..", basePackage + ".config..")
                .should().dependOnClassesThat().resideInAPackage("io.github.dhluong90.bpm..")
                .as("HEX-05 only engine adapters import the Horus engines")
                .allowEmptyShould(true)
        );
    }

    /** Runs every rule and throws on the first violation. */
    public static void check(JavaClasses classes, String basePackage) {
        all(basePackage).forEach(rule -> rule.check(classes));
    }
}
