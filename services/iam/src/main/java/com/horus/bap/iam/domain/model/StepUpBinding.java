package com.horus.bap.iam.domain.model;

import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.util.HexFormat;
import java.util.Map;
import java.util.TreeMap;
import java.util.regex.Pattern;

/**
 * What the customer approves: an action and a flat map of facts, for example the payment id, the debtor account, the
 * creditor and the amount. Only a keyed hash of the canonical text is kept, so iam never stores the facts themselves.
 *
 * <p>Canonical text: the action, then each entry in key order as {@code key=<length>:<value>}, one per line. The length
 * prefix makes the encoding unambiguous whatever the values contain.
 */
public record StepUpBinding(String action, Map<String, String> facts) {

    public static final int MAX_FACTS = 16;
    public static final int MAX_VALUE_LENGTH = 256;
    private static final Pattern KEY = Pattern.compile("[a-zA-Z][a-zA-Z0-9]{0,39}");
    private static final Pattern ACTION = Pattern.compile("[A-Z][A-Z0-9_]{0,39}");

    public StepUpBinding {
        if (action == null || !ACTION.matcher(action).matches()) {
            throw new IllegalArgumentException("action must be an upper-case code");
        }
        if (facts == null || facts.isEmpty() || facts.size() > MAX_FACTS) {
            throw new IllegalArgumentException("binding must have 1 to " + MAX_FACTS + " entries");
        }
        for (Map.Entry<String, String> e : facts.entrySet()) {
            if (e.getKey() == null || !KEY.matcher(e.getKey()).matches()) {
                throw new IllegalArgumentException("binding keys are letters and digits, starting with a letter");
            }
            if (e.getValue() == null || e.getValue().isEmpty() || e.getValue().length() > MAX_VALUE_LENGTH) {
                throw new IllegalArgumentException("binding value of " + e.getKey() + " must be 1 to " + MAX_VALUE_LENGTH + " characters");
            }
        }
        facts = Map.copyOf(facts);
    }

    /** The canonical text, prefixed with a context (the challenge id, or an idempotency scope). Hash it with a key; never store it. */
    public String canonical(String context) {
        StringBuilder text = new StringBuilder(context).append('\n').append(action).append('\n');
        new TreeMap<>(facts).forEach((k, v) -> text.append(k).append('=').append(v.length()).append(':').append(v).append('\n'));
        return text.toString();
    }

    /** SHA-256 as lower-case hex, for high-entropy values such as the step-up token. */
    public static String sha256(String text) {
        try {
            return HexFormat.of().formatHex(MessageDigest.getInstance("SHA-256").digest(text.getBytes(StandardCharsets.UTF_8)));
        } catch (NoSuchAlgorithmException e) {
            throw new IllegalStateException(e);
        }
    }
}
