package com.horus.bap.payments.domain.model;

import java.util.regex.Pattern;

/**
 * Masks a holder name before it leaves the service that reads it (#420). The first word stays in full; every later word keeps
 * its first letter and ends in {@code ***}. Words are separated by white space or any Unicode space separator (U+3000, NBSP); a hyphenated word counts as one word. The first
 * letter is a whole code point, so non-Latin letters are not split.
 *
 * <p>"Tan Wei Ming" becomes "Tan W*** M***"; "Lim" stays "Lim".
 */
public final class HolderNameMask {

    private static final String STARS = "***";
    private static final Pattern SEPARATORS = Pattern.compile("[\\s\\p{Z}]+");

    private HolderNameMask() {
    }

    public static String mask(String name) {
        if (name == null) {
            return null;
        }
        String trimmed = SEPARATORS.matcher(name).replaceAll(" ").strip();
        if (trimmed.isEmpty()) {
            return "";
        }
        String[] words = SEPARATORS.split(trimmed);
        StringBuilder out = new StringBuilder(words[0]);
        for (int i = 1; i < words.length; i++) {
            out.append(' ').appendCodePoint(words[i].codePointAt(0)).append(STARS);
        }
        return out.toString();
    }
}
