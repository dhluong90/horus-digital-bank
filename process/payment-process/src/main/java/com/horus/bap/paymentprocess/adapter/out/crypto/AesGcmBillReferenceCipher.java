package com.horus.bap.paymentprocess.adapter.out.crypto;

import com.horus.bap.paymentprocess.application.port.out.BillReferenceCipher;
import java.nio.charset.StandardCharsets;
import java.security.GeneralSecurityException;
import java.security.SecureRandom;
import java.util.Base64;
import javax.crypto.Cipher;
import javax.crypto.Mac;
import javax.crypto.spec.GCMParameterSpec;
import javax.crypto.spec.SecretKeySpec;

/** AES-256-GCM, a fresh 96-bit nonce per copy, the tenant and payment id as associated data. The sealed text is {@code enc.v1.<base64url>}. */
public class AesGcmBillReferenceCipher implements BillReferenceCipher {

    private static final String PREFIX = "enc.v1.";
    private static final int NONCE_BYTES = 12;
    private static final int TAG_BITS = 128;

    private final SecretKeySpec key;
    private final SecretKeySpec fingerprintKey;
    private final SecureRandom random = new SecureRandom();

    public AesGcmBillReferenceCipher(String secret) {
        if (secret == null || secret.length() < 32) {
            throw new IllegalArgumentException("the bill reference key must be at least 32 characters");
        }
        try {
            Mac mac = Mac.getInstance("HmacSHA256");
            mac.init(new SecretKeySpec(secret.getBytes(StandardCharsets.UTF_8), "HmacSHA256"));
            this.key = new SecretKeySpec(mac.doFinal("seal".getBytes(StandardCharsets.UTF_8)), "AES");
            this.fingerprintKey = new SecretKeySpec(mac.doFinal("fingerprint".getBytes(StandardCharsets.UTF_8)), "HmacSHA256");
        } catch (GeneralSecurityException e) {
            throw new IllegalStateException(e);
        }
    }

    @Override
    public String seal(String tenantId, String paymentId, String reference) {
        try {
            byte[] nonce = new byte[NONCE_BYTES];
            random.nextBytes(nonce);
            Cipher cipher = Cipher.getInstance("AES/GCM/NoPadding");
            cipher.init(Cipher.ENCRYPT_MODE, key, new GCMParameterSpec(TAG_BITS, nonce));
            cipher.updateAAD((tenantId + "|" + paymentId).getBytes(StandardCharsets.UTF_8));
            byte[] sealed = cipher.doFinal(reference.getBytes(StandardCharsets.UTF_8));
            byte[] all = new byte[nonce.length + sealed.length];
            System.arraycopy(nonce, 0, all, 0, nonce.length);
            System.arraycopy(sealed, 0, all, nonce.length, sealed.length);
            return PREFIX + Base64.getUrlEncoder().withoutPadding().encodeToString(all);
        } catch (GeneralSecurityException e) {
            throw new IllegalStateException("the bill reference could not be sealed", e);
        }
    }

    @Override
    public String open(String tenantId, String paymentId, String sealed) {
        try {
            if (!isSealed(sealed)) {
                throw new IllegalStateException("unknown sealed bill reference");
            }
            byte[] all = Base64.getUrlDecoder().decode(sealed.substring(PREFIX.length()));
            Cipher cipher = Cipher.getInstance("AES/GCM/NoPadding");
            cipher.init(Cipher.DECRYPT_MODE, key, new GCMParameterSpec(TAG_BITS, all, 0, NONCE_BYTES));
            cipher.updateAAD((tenantId + "|" + paymentId).getBytes(StandardCharsets.UTF_8));
            return new String(cipher.doFinal(all, NONCE_BYTES, all.length - NONCE_BYTES), StandardCharsets.UTF_8);
        } catch (GeneralSecurityException | IllegalArgumentException e) {
            throw new IllegalStateException("the bill reference could not be opened", e);
        }
    }

    @Override
    public String fingerprint(String tenantId, String value) {
        try {
            Mac mac = Mac.getInstance("HmacSHA256");
            mac.init(fingerprintKey);
            return java.util.HexFormat.of().formatHex(mac.doFinal((tenantId + "|" + value).getBytes(StandardCharsets.UTF_8)));
        } catch (GeneralSecurityException e) {
            throw new IllegalStateException("the fingerprint could not be made", e);
        }
    }

    @Override
    public boolean isSealed(String text) {
        return text != null && text.startsWith(PREFIX);
    }
}
