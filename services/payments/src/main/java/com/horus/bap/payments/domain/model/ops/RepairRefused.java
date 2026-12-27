package com.horus.bap.payments.domain.model.ops;

/** A rule of the repair queue refused the call. {@code code} is the stable error code; the application layer maps {@code type} to the HTTP status. */
public final class RepairRefused extends RuntimeException {

    public enum Type { FORBIDDEN, CONFLICT, UNPROCESSABLE, VALIDATION, NOT_FOUND, OUT_OF_DATE }

    private final Type type;
    private final String code;

    public RepairRefused(Type type, String code, String message) {
        super(message);
        this.type = type;
        this.code = code;
    }

    public Type type() {
        return type;
    }

    public String code() {
        return code;
    }
}
