package com.horus.bap.paymentsbff;

import static org.assertj.core.api.Assertions.assertThat;

import com.horus.bap.commons.archrules.HexagonalRules;
import com.tngtech.archunit.core.importer.ClassFileImporter;
import com.tngtech.archunit.core.importer.ImportOption;
import org.junit.jupiter.api.Test;

class ArchitectureTest {

    @Test
    void followsTheHexagonalLayout() {
        var classes = new ClassFileImporter()
            .withImportOption(new ImportOption.DoNotIncludeTests())
            .importPackages("com.horus.bap.paymentsbff");
        HexagonalRules.check(classes, "com.horus.bap.paymentsbff");
    }

    /** One client for the payments service, so a gateway added later cannot read its states without the customer mapping (#661). */
    @Test
    void onlyThePaymentsClientKnowsWhereThePaymentsServiceIs() {
        var classes = new ClassFileImporter()
            .withImportOption(new ImportOption.DoNotIncludeTests())
            .importPackages("com.horus.bap.paymentsbff");
        var callers = classes.stream().flatMap(c -> c.getMethodCallsFromSelf().stream())
            .filter(c -> c.getTargetOwner().getSimpleName().equals("ProcessProperties") && c.getName().equals("paymentsUrl"))
            .map(c -> c.getOwner().getFullName().replaceAll("\\(.*", "")).toList();
        assertThat(callers).containsExactly("com.horus.bap.paymentsbff.config.BeanConfig.paymentsClient");
    }
}
