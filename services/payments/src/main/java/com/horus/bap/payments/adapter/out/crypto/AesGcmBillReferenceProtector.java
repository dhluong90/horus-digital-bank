package com.horus.bap.payments.adapter.out.crypto;

import com.horus.bap.payments.application.port.out.BillReferenceProtector;
import java.nio.charset.StandardCharsets;
import java.security.GeneralSecurityException;
import java.security.SecureRandom;
import java.util.Base64;
import java.util.HexFormat;
import javax.crypto.Cipher;
import javax.crypto.Mac;
import javax.crypto.spec.GCMParameterSpec;
import javax.crypto.spec.SecretKeySpec;

/**
 * AES-256-GCM with a fresh 96-bit nonce and the tenant as associated data. One secret from the environment gives two keys, one to
 * seal and one for the blind index, each derived with HMAC-SHA-256 and a label. The sealed text is {@code v1.<base64url nonce+cipher>}.
 */
public class AesGcmBillReferenceProtector implements BillReferenceProtector {

    private static final String PREFIX = "v1.";
    private static final int NONCE_BYTES = 12;
    private static final int TAG_BITS = 128;

    private final SecretKeySpec sealKey;
    private final SecretKeySpec indexKey;
    private final SecureRandom random = new SecureRandom();

    public AesGcmBillReferenceProtector(String secret) {
        if (secret == null || secret.length() < 32) {
            throw new IllegalArgumentException("the bill reference key must be at least 32 characters");
        }
        this.sealKey = new SecretKeySpec(derive(secret, "seal"), "AES");
        this.indexKey = new SecretKeySpec(derive(secret, "index"), "HmacSHA256");
    }

    @Override
    public String seal(String tenantId, String reference) {
        try {
            byte[] nonce = new byte[NONCE_BYTES];
            random.nextBytes(nonce);
            Cipher cipher = Cipher.getInstance("AES/GCM/NoPadding");
            cipher.init(Cipher.ENCRYPT_MODE, sealKey, new GCMParameterSpec(TAG_BITS, nonce));
            cipher.updateAAD(tenantId.getBytes(StandardCharsets.UTF_8));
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
    public String open(String tenantId, String sealed) {
        try {
            if (sealed == null || !sealed.startsWith(PREFIX)) {
                throw new IllegalStateException("unknown sealed bill reference");
            }
            byte[] all = Base64.getUrlDecoder().decode(sealed.substring(PREFIX.length()));
            Cipher cipher = Cipher.getInstance("AES/GCM/NoPadding");
            cipher.init(Cipher.DECRYPT_MODE, sealKey, new GCMParameterSpec(TAG_BITS, all, 0, NONCE_BYTES));
            cipher.updateAAD(tenantId.getBytes(StandardCharsets.UTF_8));
            return new String(cipher.doFinal(all, NONCE_BYTES, all.length - NONCE_BYTES), StandardCharsets.UTF_8);
        } catch (GeneralSecurityException | IllegalArgumentException e) {
            throw new IllegalStateException("the bill reference could not be opened", e);
        }
    }

    @Override
    public String blindIndex(String tenantId, String reference) {
        return HexFormat.of().formatHex(hmac(indexKey, tenantId + "|" + reference.trim()));
    }

    private static byte[] derive(String secret, String label) {
        return hmac(new SecretKeySpec(secret.getBytes(StandardCharsets.UTF_8), "HmacSHA256"), label);
    }

    private static byte[] hmac(SecretKeySpec key, String text) {
        try {
            Mac mac = Mac.getInstance("HmacSHA256");
            mac.init(key);
            return mac.doFinal(text.getBytes(StandardCharsets.UTF_8));
        } catch (GeneralSecurityException e) {
            throw new IllegalStateException(e);
        }
    }
}
