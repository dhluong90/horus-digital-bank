package com.horus.bap.paymentprocess.application.port.out;

/** A service this one depends on refused the request (a 4xx other than timeout or throttling); sending it again will not help. */
public class DownstreamRejectedException extends RuntimeException {
    public DownstreamRejectedException(String message, Throwable cause) {
        super(message, cause);
    }
}
