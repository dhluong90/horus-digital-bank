package com.horus.bap.iam.adapter.out.crypto;

import com.horus.bap.iam.application.port.out.StepUpHasher;
import java.nio.charset.StandardCharsets;
import java.security.GeneralSecurityException;
import java.util.HexFormat;
import javax.crypto.Mac;
import javax.crypto.spec.SecretKeySpec;

/** HMAC-SHA256 with a key from the environment (or a vault), never from a file. */
public class HmacStepUpHasher implements StepUpHasher {

    private static final String ALGORITHM = "HmacSHA256";
    private final SecretKeySpec key;

    public HmacStepUpHasher(String key) {
        if (key == null || key.length() < 32) {
            throw new IllegalArgumentException("the step-up binding key must be at least 32 characters");
        }
        this.key = new SecretKeySpec(key.getBytes(StandardCharsets.UTF_8), ALGORITHM);
    }

    @Override
    public String hash(String text) {
        try {
            Mac mac = Mac.getInstance(ALGORITHM);
            mac.init(key);
            return HexFormat.of().formatHex(mac.doFinal(text.getBytes(StandardCharsets.UTF_8)));
        } catch (GeneralSecurityException e) {
            throw new IllegalStateException(e);
        }
    }
}
