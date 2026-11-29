package com.horus.bap.iam.application.service;

/** Raised when a requested device binding does not exist under the tenant and party. */
public class DeviceNotFound extends RuntimeException {

    private final String code;

    public DeviceNotFound(String code, String message) {
        super(message);
        this.code = code;
    }

    public String code() {
        return code;
    }
}
