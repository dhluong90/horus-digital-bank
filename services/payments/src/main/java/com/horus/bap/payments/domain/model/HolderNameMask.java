package com.horus.bap.payments.domain.model;

/**
 * Masks a holder name before it leaves the service that reads it (#420). The first word stays in full; every later word keeps
 * its first letter and ends in {@code ***}. Words are separated by white space; a hyphenated word counts as one word. The first
 * letter is a whole code point, so non-Latin letters are not split.
 *
 * <p>"Tan Wei Ming" becomes "Tan W*** M***"; "Lim" stays "Lim".
 */
public final class HolderNameMask {

    private static final String STARS = "***";

    private HolderNameMask() {
    }

    public static String mask(String name) {
        if (name == null) {
            return null;
        }
        String trimmed = name.strip();
        if (trimmed.isEmpty()) {
            return "";
        }
        String[] words = trimmed.split("\\s+");
        StringBuilder out = new StringBuilder(words[0]);
        for (int i = 1; i < words.length; i++) {
            out.append(' ').appendCodePoint(words[i].codePointAt(0)).append(STARS);
        }
        return out.toString();
    }
}
