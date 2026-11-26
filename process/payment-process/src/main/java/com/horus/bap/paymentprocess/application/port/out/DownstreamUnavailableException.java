package com.horus.bap.paymentprocess.application.port.out;

/** A service this one depends on did not answer, or answered with a server error. */
public class DownstreamUnavailableException extends RuntimeException {
    public DownstreamUnavailableException(String message, Throwable cause) {
        super(message, cause);
    }
}
