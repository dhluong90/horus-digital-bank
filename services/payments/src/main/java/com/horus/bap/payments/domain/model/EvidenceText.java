package com.horus.bap.payments.domain.model;

import com.horus.bap.commons.web.ProblemException;
import java.text.Normalizer;
import java.util.regex.Pattern;

/**
 * The customer's own words on a recall (#319, An L1). They are stored, shown to an operator and sent to the hub, so they are
 * cleaned on the way in: line breaks and tabs become one space, the length is counted in characters (code points) and capped,
 * and only letters (any script, so Vietnamese keeps its accents), digits, spaces and a short list of plain punctuation are
 * accepted. Markup, control and format characters, backslash, backtick and emoji are refused rather than silently changed, so
 * what the operator reads is what the customer wrote.
 */
public final class EvidenceText {

    private static final Pattern WHITESPACE = Pattern.compile("[\\s\\p{Cc}]+");
    private static final Pattern ALLOWED = Pattern.compile("[\\p{L}\\p{M}\\p{N} .,;:!?'\"()\\-/&@#%+_]*");

    private EvidenceText() {
    }

    /** Null when blank. Throws a 422 validation problem when too long or when a character is not allowed. */
    public static String clean(String raw, int maxLength) {
        if (raw == null) {
            return null;
        }
        String text = Normalizer.normalize(raw, Normalizer.Form.NFC).strip();
        text = WHITESPACE.matcher(text).replaceAll(" ");
        if (text.isEmpty()) {
            return null;
        }
        if (text.codePointCount(0, text.length()) > maxLength) {
            throw ProblemException.validation("evidence", "must be at most " + maxLength + " characters");
        }
        if (!ALLOWED.matcher(text).matches()) {
            throw ProblemException.validation("evidence", "may hold letters, digits, spaces and . , ; : ! ? ' \" ( ) - / & @ # % + _ only");
        }
        return text;
    }

    /** At most {@code limit} characters, never cutting a character in two. */
    public static String cut(String text, int limit) {
        if (text == null || text.codePointCount(0, text.length()) <= limit) {
            return text;
        }
        return text.substring(0, text.offsetByCodePoints(0, limit));
    }
}
