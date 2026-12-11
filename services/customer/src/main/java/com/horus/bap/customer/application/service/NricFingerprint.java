package com.horus.bap.customer.application.service;

import java.nio.charset.StandardCharsets;
import java.security.GeneralSecurityException;
import java.security.MessageDigest;
import java.util.HexFormat;
import java.util.Locale;
import java.util.Map;
import java.util.Optional;
import javax.crypto.Mac;
import javax.crypto.spec.SecretKeySpec;

/** Keyed HMAC-SHA256 fingerprint of a normalised NRIC, one key per tenant. The NRIC is never stored or logged. */
public final class NricFingerprint {

    private final Map<String, byte[]> keys;

    public NricFingerprint(Map<String, String> keysByTenant) {
        var copy = new java.util.HashMap<String, byte[]>();
        keysByTenant.forEach((tenant, key) -> {
            if (key != null && !key.isBlank()) {
                copy.put(tenant, key.getBytes(StandardCharsets.UTF_8));
            }
        });
        this.keys = Map.copyOf(copy);
    }

    /** Hex HMAC of the trimmed, upper-cased NRIC; empty when the tenant has no key configured. */
    public Optional<String> of(String tenantId, String nric) {
        byte[] key = keys.get(tenantId);
        if (key == null || nric == null) {
            return Optional.empty();
        }
        try {
            Mac mac = Mac.getInstance("HmacSHA256");
            mac.init(new SecretKeySpec(key, "HmacSHA256"));
            byte[] tag = mac.doFinal(nric.trim().toUpperCase(Locale.ROOT).getBytes(StandardCharsets.UTF_8));
            return Optional.of(HexFormat.of().formatHex(tag));
        } catch (GeneralSecurityException e) {
            throw new IllegalStateException("HmacSHA256 unavailable", e);
        }
    }

    /** Constant-time comparison of the fingerprint of {@code nric} with the stored hex value. */
    public boolean matches(String tenantId, String nric, String storedHex) {
        if (storedHex == null) {
            return false;
        }
        return of(tenantId, nric)
                .map(h -> MessageDigest.isEqual(h.getBytes(StandardCharsets.UTF_8), storedHex.getBytes(StandardCharsets.UTF_8)))
                .orElse(false);
    }

    @Override
    public String toString() {
        return "NricFingerprint[tenants=" + keys.keySet() + "]";
    }
}
