package com.horus.bap.paymenthubacl;

import com.horus.bap.commons.archrules.HexagonalRules;
import com.tngtech.archunit.core.importer.ClassFileImporter;
import com.tngtech.archunit.core.importer.ImportOption;
import org.junit.jupiter.api.Test;

class ArchitectureTest {

    @Test
    void followsTheHexagonalLayout() {
        var classes = new ClassFileImporter()
            .withImportOption(new ImportOption.DoNotIncludeTests())
            .importPackages("com.horus.bap.paymenthubacl");
        HexagonalRules.check(classes, "com.horus.bap.paymenthubacl");
    }
}
