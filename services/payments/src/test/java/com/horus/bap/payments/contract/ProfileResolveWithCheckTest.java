package com.horus.bap.payments.contract;

import static org.assertj.core.api.Assertions.assertThat;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.concurrent.TimeUnit;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

/**
 * Issue #290 (review of #280, gap 1): {@code tools/apply-profile.sh --check} validates the SGQR decoder's {@code resolveWith} map, so a
 * typo in a bank profile is refused before it is applied instead of failing a customer's QR payment at run time.
 */
class ProfileResolveWithCheckTest {

    private static final String BANK_A_SGQR =
            "SGQR:          { plugin: QR_DECODER, provider: sgqr, resolveWith: { MOBILE: PAYNOW_MOBILE, NRIC: PAYNOW_NRIC, UEN: PAYNOW_UEN } }";

    @TempDir
    Path tmp;

    @Test
    void bankAProfilePasses() throws Exception {
        Result r = check(bankA());
        assertThat(r.exitCode()).as(r.output()).isZero();
    }

    @Test
    void aTargetMethodThatDoesNotExistIsRefused() throws Exception {
        Result r = check(bankA().replace("UEN: PAYNOW_UEN }", "UEN: PAYNOW_UENX }"));
        assertThat(r.exitCode()).isNotZero();
        assertThat(r.output()).contains("methods.SGQR.resolveWith.UEN: RESOLVE_WITH_METHOD_UNKNOWN 'PAYNOW_UENX'");
    }

    @Test
    void aTargetThatIsNotAProxyDirectoryIsRefused() throws Exception {
        Result r = check(bankA().replace("MOBILE: PAYNOW_MOBILE,", "MOBILE: BILLERS,"));
        assertThat(r.exitCode()).isNotZero();
        assertThat(r.output()).contains("methods.SGQR.resolveWith.MOBILE: RESOLVE_WITH_NOT_PROXY_DIRECTORY 'BILLERS'");
    }

    @Test
    void aTargetResolvingAnotherProxyTypeIsRefused() throws Exception {
        // A merchant QR carries a UEN; resolving it through the NRIC directory would look up the wrong register.
        Result r = check(bankA().replace("UEN: PAYNOW_UEN }", "UEN: PAYNOW_NRIC }"));
        assertThat(r.exitCode()).isNotZero();
        assertThat(r.output()).contains("methods.SGQR.resolveWith.UEN: RESOLVE_WITH_PROXY_TYPE_MISMATCH 'PAYNOW_NRIC'");
    }

    @Test
    void aQrDecoderWithoutResolveWithIsRefused() throws Exception {
        Result r = check(bankA().replace(BANK_A_SGQR, "SGQR:          { plugin: QR_DECODER, provider: sgqr }"));
        assertThat(r.exitCode()).isNotZero();
        assertThat(r.output()).contains("methods.SGQR: RESOLVE_WITH_MISSING");
    }

    @Test
    void resolveWithOnAnotherPluginIsRefused() throws Exception {
        Result r = check(bankA().replace(
                "PAYNOW_NRIC:   { plugin: PROXY_DIRECTORY, provider: hub, proxyType: NRIC }",
                "PAYNOW_NRIC:   { plugin: PROXY_DIRECTORY, provider: hub, proxyType: NRIC, resolveWith: { NRIC: PAYNOW_NRIC } }"));
        assertThat(r.exitCode()).isNotZero();
        assertThat(r.output()).contains("methods.PAYNOW_NRIC: RESOLVE_WITH_NOT_QR_DECODER");
    }

    @Test
    void blockStyleYamlIsCheckedTheSameWay() throws Exception {
        String block = """
                SGQR:
                    plugin: QR_DECODER
                    provider: sgqr
                    resolveWith:
                      MOBILE: PAYNOW_MOBILE
                      UEN: PAYNOW_NRIC""";
        Result r = check(bankA().replace(BANK_A_SGQR, block));
        assertThat(r.exitCode()).isNotZero();
        assertThat(r.output()).contains("methods.SGQR.resolveWith.UEN: RESOLVE_WITH_PROXY_TYPE_MISMATCH 'PAYNOW_NRIC'")
                .doesNotContain("resolveWith.MOBILE");
    }

    private static String bankA() throws IOException {
        String profile = Files.readString(repoRoot().resolve("profiles/bank-a/profile.yaml"));
        assertThat(profile).as("bank-a SGQR line this test edits").contains(BANK_A_SGQR);
        return profile;
    }

    private Result check(String profile) throws Exception {
        Path file = Files.createTempFile(tmp, "profile-", ".yaml");
        Files.writeString(file, profile);
        Process p = new ProcessBuilder("bash", repoRoot().resolve("tools/apply-profile.sh").toString(), "--check", file.toString())
                .redirectErrorStream(true)
                .start();
        String output = new String(p.getInputStream().readAllBytes(), StandardCharsets.UTF_8);
        assertThat(p.waitFor(30, TimeUnit.SECONDS)).as("apply-profile.sh finished").isTrue();
        return new Result(p.exitValue(), output);
    }

    private static Path repoRoot() {
        Path dir = Path.of("").toAbsolutePath();
        while (dir != null && !Files.exists(dir.resolve("tools/apply-profile.sh"))) {
            dir = dir.getParent();
        }
        if (dir == null) {
            throw new IllegalStateException("tools/apply-profile.sh not found above " + Path.of("").toAbsolutePath());
        }
        return dir;
    }

    private record Result(int exitCode, String output) {
    }
}
