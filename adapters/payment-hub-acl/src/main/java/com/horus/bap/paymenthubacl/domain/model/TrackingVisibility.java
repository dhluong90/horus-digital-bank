package com.horus.bap.paymenthubacl.domain.model;

import java.util.ArrayList;
import java.util.List;
import java.util.Locale;

/**
 * What a customer may be told of a hub's tracker (D-137). An allowlist, never a denylist: a hub names its steps freely, so a step
 * the profile does not list is shown as the neutral step and nothing of it, its name, its agent or its place in the hub's
 * sequence, reaches the customer. The customer ladder has at most four steps; the neutral step sits second, so a consumer that
 * drops a step whose sequence is not higher than the one it holds shows the neutral step only between the first step and the
 * next real one. Names are compared trimmed and case-insensitively. The raw step stays in the message log, which no event carries.
 */
public final class TrackingVisibility {

    public static final int MAX_STEPS = 4;
    private static final java.util.regex.Pattern NAME = java.util.regex.Pattern.compile("[A-Z][A-Z0-9_]*");

    private final List<String> ladder;
    private final List<String> visible;
    private final String neutral;

    /**
     * @param visible the hub steps a customer may see, in the order they happen; at most three
     * @param neutral the step shown for any other hub step
     */
    public TrackingVisibility(List<String> visible, String neutral) {
        String neutralName = normalise(neutral);
        List<String> names = new ArrayList<>();
        for (String v : visible) {
            String n = normalise(v);
            if (!NAME.matcher(n).matches() || n.equals(neutralName) || names.contains(n)) {
                throw new IllegalArgumentException("tracking steps must be distinct names of capitals, digits and underscores: " + v);
            }
            names.add(n);
        }
        if (!NAME.matcher(neutralName).matches() || names.size() + 1 > MAX_STEPS) {
            throw new IllegalArgumentException("the customer ladder has at most " + MAX_STEPS + " steps, the neutral one included");
        }
        this.visible = List.copyOf(names);
        this.neutral = neutralName;
        List<String> all = new ArrayList<>(names);
        all.add(Math.min(1, all.size()), neutralName);
        this.ladder = List.copyOf(all);
    }

    /** SENT, then at an intermediary, then CREDITED; anything else is {@code IN_PROGRESS}. */
    public static TrackingVisibility defaults() {
        return new TrackingVisibility(List.of("SENT", "AT_INTERMEDIARY", "CREDITED"), "IN_PROGRESS");
    }

    /** The step a customer sees for a hub step: the hub step itself when listed, else the neutral step; sequence is its place on the ladder. */
    public TrackingStep forCustomer(TrackingStep hub) {
        String name = normalise(hub.step());
        if (visible.contains(name)) {
            return new TrackingStep(name, hub.agentBic(), hub.agentName(), ladder.indexOf(name) + 1, hub.trackedAt());
        }
        return new TrackingStep(neutral, null, null, ladder.indexOf(neutral) + 1, hub.trackedAt()); // no agent: it may be a hold's
    }

    private static String normalise(String name) {
        return name == null ? "" : name.trim().toUpperCase(Locale.ROOT);
    }
}
