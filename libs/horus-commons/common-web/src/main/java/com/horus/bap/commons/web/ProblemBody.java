package com.horus.bap.commons.web;

import com.fasterxml.jackson.annotation.JsonInclude;
import java.util.List;

/** The RFC 9457 body every 4xx and 5xx carries (AP-10). */
@JsonInclude(JsonInclude.Include.NON_NULL)
public record ProblemBody(String type, String title, int status, String code, String detail, String instance,
                          String correlationId, List<Violation> violations) {

    public record Violation(String field, String code, String message) {
    }

    public static ProblemBody of(int status, String code, String title, String detail, String instance,
                                 List<Violation> violations) {
        String slug = code.toLowerCase(java.util.Locale.ROOT).replace('_', '-');
        return new ProblemBody("https://errors.horus.bank/" + slug, title, status, code, detail, instance,
                Correlation.current(), violations == null || violations.isEmpty() ? null : violations);
    }
}
