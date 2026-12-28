package com.horus.bap.paymentprocess.application.port.out;

/** The payee's name could not be read now, so nothing was started. The customer may try again, and a repeating payment is tried again. */
public class NameCheckUnavailableException extends DownstreamUnavailableException {
    public NameCheckUnavailableException(Throwable cause) {
        super("the payee's name could not be read", cause);
    }
}
