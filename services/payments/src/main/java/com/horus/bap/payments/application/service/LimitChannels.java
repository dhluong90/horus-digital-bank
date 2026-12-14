package com.horus.bap.payments.application.service;

import com.horus.bap.payments.domain.model.BankLimitCap;
import java.util.LinkedHashSet;
import java.util.Locale;
import java.util.Set;

/** The channels the bank caps by. {@code ALL} is always allowed on a cap; the others come from configuration. */
public final class LimitChannels {

    private final Set<String> known;

    public LimitChannels(Set<String> channels) {
        Set<String> set = new LinkedHashSet<>();
        channels.forEach(c -> set.add(c.trim().toUpperCase(Locale.ROOT)));
        set.add(BankLimitCap.ALL_CHANNELS);
        this.known = Set.copyOf(set);
    }

    /**
     * @return the channel in upper case, or {@code ALL} when none is given
     * @throws IllegalArgumentException when it is not a configured channel, so a typo never becomes a cap that matches nothing
     */
    public String requireKnown(String channel) {
        if (channel == null || channel.isBlank()) {
            return BankLimitCap.ALL_CHANNELS;
        }
        String c = channel.trim().toUpperCase(Locale.ROOT);
        if (!known.contains(c)) {
            throw new IllegalArgumentException("channel must be one of " + new java.util.TreeSet<>(known));
        }
        return c;
    }
}
