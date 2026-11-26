package com.horus.bap.commons.web;

import java.util.List;

/** A business or protocol failure that becomes an RFC 9457 problem with a stable code (AP-10). */
public class ProblemException extends RuntimeException {

    private final int status;
    private final String code;
    private final String title;
    private final transient List<ProblemBody.Violation> violations;

    public ProblemException(int status, String code, String title, String detail) {
        this(status, code, title, detail, List.of());
    }

    public ProblemException(int status, String code, String title, String detail, List<ProblemBody.Violation> violations) {
        super(detail);
        this.status = status;
        this.code = code;
        this.title = title;
        this.violations = violations;
    }

    public static ProblemException notFound(String code, String detail) {
        return new ProblemException(404, code, "Not found", detail);
    }

    public static ProblemException conflict(String code, String detail) {
        return new ProblemException(409, code, "Conflict", detail);
    }

    public static ProblemException unprocessable(String code, String title, String detail) {
        return new ProblemException(422, code, title, detail);
    }

    public static ProblemException validation(String field, String message) {
        return new ProblemException(422, "VALIDATION_FAILED", "Validation failed", message,
                List.of(new ProblemBody.Violation(field, "INVALID", message)));
    }

    public static ProblemException unavailable(String code, String detail) {
        return new ProblemException(503, code, "Service unavailable", detail);
    }

    public int status() {
        return status;
    }

    public String code() {
        return code;
    }

    public String title() {
        return title;
    }

    public List<ProblemBody.Violation> violations() {
        return violations;
    }
}
