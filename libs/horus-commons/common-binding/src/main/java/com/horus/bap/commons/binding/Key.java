package com.horus.bap.commons.binding;

import java.util.Arrays;

/** One version of a tenant's binding key. The secret never prints. */
public record Key(String kid, byte[] secret) {

    public Key {
        if (kid == null || !kid.matches("[A-Za-z0-9_-]{1,16}")) {
            throw new IllegalArgumentException("a key id is one to sixteen letters, digits, - or _");
        }
        if (secret == null || secret.length < 32) {
            throw new IllegalArgumentException("a binding key is at least 32 bytes");
        }
        secret = secret.clone();
    }

    @Override
    public byte[] secret() {
        return secret.clone();
    }

    @Override
    public boolean equals(Object o) {
        return o instanceof Key k && kid.equals(k.kid) && Arrays.equals(secret, k.secret);
    }

    @Override
    public int hashCode() {
        return 31 * kid.hashCode() + Arrays.hashCode(secret);
    }

    @Override
    public String toString() {
        return "Key[kid=" + kid + "]";
    }
}
