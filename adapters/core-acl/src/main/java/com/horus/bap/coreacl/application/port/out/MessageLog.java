package com.horus.bap.coreacl.application.port.out;

/**
 * The ACL's append-only message log (payment flow design 7.6): every call to the core is written, with its key and
 * reference, before it is sent, so a timeout can be resolved without the core's native idempotency (capability 2).
 */
public interface MessageLog {

    void append(String tenantId, String reference, String key, String kind, String detail);

    /**
     * True when the last call with this key may have reached the core and its outcome is not known: it timed out, or the
     * ACL stopped after writing the call and before writing its answer.
     */
    boolean outcomeUnknown(String tenantId, String key);
}
