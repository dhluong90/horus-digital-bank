package com.horus.bap.paymentprocess;

import static org.assertj.core.api.Assertions.assertThat;

import com.horus.bap.paymentprocess.adapter.out.crypto.AesGcmBillReferenceCipher;
import org.junit.jupiter.api.Test;

/** M6: the idempotency fingerprint of an overseas beneficiary is keyed, so a short account number cannot be guessed from it. */
class AesGcmFingerprintTest {

    private static final String SECRET = "0123456789abcdef0123456789abcdef-secret-a";
    private final AesGcmBillReferenceCipher cipher = new AesGcmBillReferenceCipher(SECRET);

    @Test
    void theFingerprintIsStableAndNeverTheUnkeyedHash() throws Exception {
        String canonical = "{beneficiary:{accountNumber:123456789012,name:Jane Smith}}";
        String plain = java.util.HexFormat.of().formatHex(java.security.MessageDigest.getInstance("SHA-256")
                .digest(canonical.getBytes(java.nio.charset.StandardCharsets.UTF_8)));
        String fp = cipher.fingerprint("bank-a", canonical);
        assertThat(fp).isEqualTo(cipher.fingerprint("bank-a", canonical)).hasSize(64).isNotEqualTo(plain);
    }

    @Test
    void anotherKeyOrAnotherTenantGivesAnotherFingerprint() {
        String fp = cipher.fingerprint("bank-a", "x");
        assertThat(new AesGcmBillReferenceCipher("another-secret-of-at-least-32-characters").fingerprint("bank-a", "x")).isNotEqualTo(fp);
        assertThat(cipher.fingerprint("bank-b", "x")).isNotEqualTo(fp);
        assertThat(cipher.fingerprint("bank-a", "y")).isNotEqualTo(fp);
    }
}
