package com.horus.bap.paymentprocess;

import static org.assertj.core.api.Assertions.assertThat;
import static com.tngtech.archunit.lang.syntax.ArchRuleDefinition.noClasses;
import static com.tngtech.archunit.lang.syntax.ArchRuleDefinition.noMethods;

import com.horus.bap.commons.archrules.HexagonalRules;
import com.tngtech.archunit.core.domain.JavaClasses;
import com.tngtech.archunit.core.importer.ClassFileImporter;
import com.tngtech.archunit.core.importer.ImportOption;
import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import java.util.stream.Stream;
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

    @Test
    void onlyTheTenantGuardReadsTheTokenTenantOfAStep() {
        noClasses().that().doNotHaveSimpleName("TenantGuard")
            .should().callMethod(io.github.dhluong90.bpm.process.spi.AdapterCall.class, "tenantId")
            .orShould().callMethod(io.github.dhluong90.bpm.process.spi.ServiceCall.class, "tenantId")
            .because("every step takes its tenant through TenantGuard, which fails closed on a disagreeing variable (#376)")
            .check(CLASSES);
    }

    @Test
    void onlyTheTenantGuardReadsTheTenantIdVariable() throws IOException {
        Path root = sourceRoot();
        assertThat(root.resolve("com/horus/bap/paymentprocess/adapter/in/process/TenantGuard.java")).as("the scan reads the real sources").exists();
        try (Stream<Path> files = Files.walk(root)) {
            List<Path> readers = files.filter(f -> f.toString().endsWith(".java"))
                .filter(f -> !f.getFileName().toString().equals("TenantGuard.java"))
                .filter(f -> !f.getFileName().toString().equals("EngineProcessLauncher.java")) // writes the variable at start
                .filter(f -> {
                    try {
                        return Files.readString(f).contains("\"tenantId\"");
                    } catch (IOException e) {
                        throw new java.io.UncheckedIOException(e);
                    }
                }).toList();
            assertThat(readers).as("sources naming the tenantId variable").isEmpty();
        }
    }

    /** The module's sources, found from where the test classes were compiled, so the scan does not depend on the working directory (#391). */
    private static Path sourceRoot() {
        try {
            Path testClasses = Path.of(ArchitectureTest.class.getProtectionDomain().getCodeSource().getLocation().toURI());
            return testClasses.getParent().getParent().resolve("src/main/java");
        } catch (java.net.URISyntaxException e) {
            throw new IllegalStateException(e);
        }
    }
}
