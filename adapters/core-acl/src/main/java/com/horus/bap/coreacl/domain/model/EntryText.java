package com.horus.bap.coreacl.domain.model;

import java.text.Normalizer;

/**
 * The text of an entry as it may leave {@code core-acl} (D-115). Free text from another person is normalised (NFKC), stripped of
 * control and format characters and of the characters {@code < > & " '} and the backtick, collapsed and trimmed, then cut at a
 * number of code points, never UTF-16 units. A name is masked to the first letter of each word and a fixed {@code ***}.
 */
public final class EntryText {

    public static final int NOTE_MAX = 35;
    private static final String FORBIDDEN = "<>&\"'`";

    private EntryText() {
    }

    /** Cleaned text cut at {@code max} code points, or null when nothing is left. */
    public static String clean(String text, int max) {
        if (text == null) {
            return null;
        }
        String n = Normalizer.normalize(text, Normalizer.Form.NFKC);
        StringBuilder out = new StringBuilder(n.length());
        n.codePoints().forEach(cp -> {
            int type = Character.getType(cp);
            boolean control = type == Character.CONTROL || type == Character.FORMAT;
            if (Character.isWhitespace(cp) || Character.isSpaceChar(cp) || (control && (cp == '\t' || cp == '\n' || cp == '\r'))) {
                out.append(' ');
            } else if (!control && cp < 0x10000 && FORBIDDEN.indexOf(cp) >= 0) {
                // dropped
            } else if (!control) {
                out.appendCodePoint(cp);
            }
        });
        String collapsed = out.toString().replaceAll(" {2,}", " ").strip();
        if (collapsed.isEmpty()) {
            return null;
        }
        int[] cps = collapsed.codePoints().toArray();
        return cps.length <= max ? collapsed : new String(cps, 0, max).strip();
    }

    /** {@code Tan Wei Ming} becomes {@code T*** W*** M***}; null when the name cannot be masked (fail closed). */
    public static String mask(String name) {
        String clean = clean(name, 140);
        if (clean == null) {
            return null;
        }
        StringBuilder out = new StringBuilder();
        for (String word : clean.split(" ")) {
            if (word.isEmpty()) {
                continue;
            }
            if (out.length() > 0) {
                out.append(' ');
            }
            out.appendCodePoint(word.codePointAt(0)).append("***");
        }
        return out.length() == 0 ? null : out.toString();
    }
}
