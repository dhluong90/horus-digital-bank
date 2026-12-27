package com.horus.bap.payments.application.service;

import com.horus.bap.commons.web.ProblemException;
import com.horus.bap.payments.domain.model.ops.RepairRefused;
import java.nio.charset.StandardCharsets;
import java.time.Instant;
import java.util.Base64;

/** Small helpers the operations services share: the problem a refusal becomes, and the opaque cursor. */
final class OpsSupport {

    private OpsSupport() {
    }

    static ProblemException problem(RepairRefused r) {
        return switch (r.type()) {
            case FORBIDDEN -> new ProblemException(403, r.code(), "Forbidden", r.getMessage());
            case CONFLICT -> ProblemException.conflict(r.code(), r.getMessage());
            case UNPROCESSABLE -> ProblemException.unprocessable(r.code(), "Unprocessable", r.getMessage());
            case VALIDATION -> ProblemException.validation("body", r.getMessage());
            case NOT_FOUND -> ProblemException.notFound(r.code(), r.getMessage());
            case OUT_OF_DATE -> new ProblemException(412, r.code(), "Precondition failed", r.getMessage());
        };
    }

    /** The place a page ended: a time and an id, packed so the caller treats it as opaque. */
    record Position(Instant at, String id) {
    }

    static String encode(Instant at, String id) {
        String raw = at.getEpochSecond() + ":" + at.getNano() + ":" + id;
        return Base64.getUrlEncoder().withoutPadding().encodeToString(raw.getBytes(StandardCharsets.UTF_8));
    }

    static Position decode(String cursor) {
        if (cursor == null || cursor.isBlank()) {
            return null;
        }
        try {
            String raw = new String(Base64.getUrlDecoder().decode(cursor), StandardCharsets.UTF_8);
            String[] p = raw.split(":", 3);
            return new Position(Instant.ofEpochSecond(Long.parseLong(p[0]), Long.parseLong(p[1])), p[2]);
        } catch (RuntimeException e) {
            throw ProblemException.validation("cursor", "The cursor is not one this service issued.");
        }
    }

    static int limit(int asked, int def, int max) {
        int n = asked <= 0 ? def : asked;
        if (n > max) {
            throw ProblemException.validation("limit", "limit must be 1 to " + max);
        }
        return n;
    }
}
