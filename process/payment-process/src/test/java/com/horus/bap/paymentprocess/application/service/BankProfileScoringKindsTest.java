package com.horus.bap.paymentprocess.application.service;

import static org.assertj.core.api.Assertions.assertThat;

import java.nio.file.Files;
import java.nio.file.Path;
import java.util.Set;
import java.util.TreeSet;
import java.util.regex.Matcher;
import java.util.regex.Pattern;
import org.junit.jupiter.api.Test;

/**
 * The bank profile turns scam scoring on, so the payee kinds its payment types use must all be ones the scoring step sends (#717). The flow tests run
 * with scoring off, as the compose default does, which is how PayNow, bills and QR went unscored-tested before.
 */
class BankProfileScoringKindsTest {

    /** Creditor kinds the scoring step sends by their own scheme: an account, a PayNow proxy, a biller code, an overseas beneficiary. */
    private static final Set<String> SCORED_KINDS = Set.of("ACCOUNT", "PROXY", "BILLER", "OVERSEAS");

    private static String profile() throws Exception {
        for (Path p = Path.of("").toAbsolutePath(); p != null; p = p.getParent()) {
            Path f = p.resolve("profiles/bank-a/profile.yaml");
            if (Files.exists(f)) {
                return Files.readString(f);
            }
        }
        throw new IllegalStateException("profiles/bank-a/profile.yaml not found");
    }

    @Test
    void bankAProfileScoresPayeesAndEveryKindItsTypesUseIsSent() throws Exception {
        String yaml = profile();
        assertThat(yaml).containsPattern("(?m)^\\s+scamSignals:\\s*true\\s*$");
        Set<String> kinds = new TreeSet<>();
        Matcher m = Pattern.compile("creditorKinds:\\s*\\[([^\\]]*)\\]").matcher(yaml);
        while (m.find()) {
            for (String k : m.group(1).split(",")) {
                kinds.add(k.trim());
            }
        }
        assertThat(kinds).isNotEmpty().isSubsetOf(SCORED_KINDS);
    }
}
