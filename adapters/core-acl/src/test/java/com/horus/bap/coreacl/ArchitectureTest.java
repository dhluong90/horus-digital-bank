package com.horus.bap.coreacl;

import com.horus.bap.commons.archrules.HexagonalRules;
import com.horus.bap.commons.web.Caller;
import com.tngtech.archunit.core.importer.ClassFileImporter;
import com.tngtech.archunit.core.importer.ImportOption;
import org.junit.jupiter.api.Test;

import static com.tngtech.archunit.lang.syntax.ArchRuleDefinition.noClasses;

class ArchitectureTest {

    @Test
    void followsTheHexagonalLayout() {
        var classes = new ClassFileImporter()
            .withImportOption(new ImportOption.DoNotIncludeTests())
            .importPackages("com.horus.bap.coreacl");
        HexagonalRules.check(classes, "com.horus.bap.coreacl");
    }

    /** ADR-0010: payments-svc asserts a customer at iam only. An ACL never trusts a customer named in a header (#398). */
    @Test
    void neverTrustsACustomerNamedByTheCaller() {
        var classes = new ClassFileImporter()
            .withImportOption(new ImportOption.DoNotIncludeTests())
            .importPackages("com.horus.bap.coreacl");
        noClasses().should().callMethod(Caller.class, "requireCustomer").check(classes);
    }
}
