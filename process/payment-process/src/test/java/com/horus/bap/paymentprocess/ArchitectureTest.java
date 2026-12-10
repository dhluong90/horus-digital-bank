package com.horus.bap.paymentprocess;

import static com.tngtech.archunit.lang.syntax.ArchRuleDefinition.noClasses;
import static com.tngtech.archunit.lang.syntax.ArchRuleDefinition.noMethods;

import com.horus.bap.commons.archrules.HexagonalRules;
import com.tngtech.archunit.core.domain.JavaClasses;
import com.tngtech.archunit.core.importer.ClassFileImporter;
import com.tngtech.archunit.core.importer.ImportOption;
import org.junit.jupiter.api.Test;

class ArchitectureTest {

    private static final JavaClasses CLASSES = new ClassFileImporter()
        .withImportOption(new ImportOption.DoNotIncludeTests())
        .importPackages("com.horus.bap.paymentprocess");

    @Test
    void followsTheHexagonalLayout() {
        HexagonalRules.check(CLASSES, "com.horus.bap.paymentprocess");
    }

    @Test
    void hasNoLedgerClient() {
        noClasses().should().haveSimpleNameContaining("Ledger")
            .because("the ledger left the digital bank (D-080); payment-process posts nothing")
            .check(CLASSES);
    }

    @Test
    void hasNoHoldCaptureOrV1OrderCompletion() {
        noMethods().should().haveNameMatching("placeHold|capture|captureWithScheme|completeOrder")
            .because("payment-process drives Payment Order v2 only and neither holds nor posts money itself (#282, D-080)")
            .check(CLASSES);
    }
}
