package com.horus.bap.commons.web;

/** Makes text that a caller can influence safe for one log line: control characters become spaces and the length is capped. */
final class LogSafe {

    private static final int MAX = 300;

    private LogSafe() {
    }

    static String clean(String text) {
        if (text == null) {
            return "";
        }
        String flat = text.replaceAll("[\\p{Cntrl}\\u0085\\u2028\\u2029]+", " ");
        return flat.length() > MAX ? flat.substring(0, MAX) : flat;
    }
}
