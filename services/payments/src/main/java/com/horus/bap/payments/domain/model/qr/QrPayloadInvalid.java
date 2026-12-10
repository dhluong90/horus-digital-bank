package com.horus.bap.payments.domain.model.qr;

import java.util.Objects;

/**
 * A QR payload that does not decode (contract {@code QR_PAYLOAD_INVALID}). It names only one of three reasons and never the tag,
 * offset or content that failed, so the answer cannot be used to probe the decoder.
 */
public final class QrPayloadInvalid extends RuntimeException {

    /** The only reasons the contract allows. */
    public enum Reason { FORMAT, CRC, LENGTH }

    private final Reason reason;

    public QrPayloadInvalid(Reason reason) {
        super("The QR code could not be read.", null, false, false);
        this.reason = Objects.requireNonNull(reason, "reason");
    }

    public Reason reason() {
        return reason;
    }
}
