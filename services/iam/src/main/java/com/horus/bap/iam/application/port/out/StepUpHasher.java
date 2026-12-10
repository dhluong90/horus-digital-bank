package com.horus.bap.iam.application.port.out;

/** Keyed hash (HMAC-SHA256) of low-entropy text such as binding facts, so a database reader cannot brute-force them back. */
public interface StepUpHasher {

    /** Lower-case hex of the keyed hash. */
    String hash(String text);
}
