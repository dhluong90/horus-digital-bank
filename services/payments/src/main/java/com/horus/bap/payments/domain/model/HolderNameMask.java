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

    /**
     * The stricter mask: every word, the first too, keeps only its first letter and ends in {@code ***}. It is the mask the core puts on the
     * counterparty of an entry, so a payee reads the same in the activity list, on the receipt and in the entry. "Lim M*** L***" and
     * "Lim Mei Ling" both become "L*** M*** L***"; masking twice changes nothing.
     */
    public static String maskInitials(String name) {
        if (name == null) {
            return null;
        }
        String trimmed = SEPARATORS.matcher(name).replaceAll(" ").strip();
        if (trimmed.isEmpty()) {
            return "";
        }
        StringBuilder out = new StringBuilder();
        for (String word : SEPARATORS.split(trimmed)) {
            if (out.length() > 0) {
                out.append(' ');
            }
            out.appendCodePoint(word.codePointAt(0)).append(STARS);
        }
        return out.toString();
    }
}
