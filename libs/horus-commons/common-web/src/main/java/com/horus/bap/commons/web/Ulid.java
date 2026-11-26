package com.horus.bap.commons.web;

import java.security.SecureRandom;

/** ULID generator (26 characters, Crockford base32, sortable by time). Public ids are a type prefix plus a ULID (AP-14). */
public final class Ulid {

    private static final char[] ALPHABET = "0123456789ABCDEFGHJKMNPQRSTVWXYZ".toCharArray();
    private static final SecureRandom RANDOM = new SecureRandom();

    private Ulid() {
    }

    public static String next() {
        return encode(System.currentTimeMillis(), randomBytes());
    }

    /** Type-prefixed id, for example {@code pmt_01JZ9K3Q7M8T3V5R4N6P2B1CFA}. */
    public static String prefixed(String prefix) {
        return prefix + "_" + next();
    }

    static String encode(long millis, byte[] random) {
        char[] out = new char[26];
        long t = millis;
        for (int i = 9; i >= 0; i--) {
            out[i] = ALPHABET[(int) (t & 31)];
            t >>>= 5;
        }
        // 80 random bits as 16 base32 characters
        int bits = 0;
        int acc = 0;
        int idx = 10;
        for (byte b : random) {
            acc = (acc << 8) | (b & 0xff);
            bits += 8;
            while (bits >= 5 && idx < 26) {
                out[idx++] = ALPHABET[(acc >> (bits - 5)) & 31];
                bits -= 5;
            }
            acc &= (1 << bits) - 1;
        }
        return new String(out);
    }

    private static byte[] randomBytes() {
        byte[] bytes = new byte[10];
        RANDOM.nextBytes(bytes);
        return bytes;
    }
}
