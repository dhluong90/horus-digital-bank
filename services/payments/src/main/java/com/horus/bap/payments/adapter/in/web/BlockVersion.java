package com.horus.bap.payments.adapter.in.web;

import com.horus.bap.commons.web.ProblemException;

/** Reads the {@code If-Match} version of an operator decision. */
final class BlockVersion {

    private BlockVersion() {
    }

    static long parse(String header) {
        if (header == null || header.isBlank()) {
            throw new ProblemException(428, "PRECONDITION_REQUIRED", "Precondition required",
                "If-Match header carrying the current resource ETag version is required.");
        }
        String n = header.trim();
        if (n.startsWith("W/")) {
            n = n.substring(2).trim();
        }
        if (n.length() >= 2 && n.startsWith("\"") && n.endsWith("\"")) {
            n = n.substring(1, n.length() - 1);
        }
        try {
            return Long.parseLong(n);
        } catch (NumberFormatException e) {
            throw ProblemException.validation("If-Match", "must carry an integer version ETag");
        }
    }
}
