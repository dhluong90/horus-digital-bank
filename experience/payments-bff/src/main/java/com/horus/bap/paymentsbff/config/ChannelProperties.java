package com.horus.bap.paymentsbff.config;

import java.util.LinkedHashMap;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import org.springframework.boot.context.properties.ConfigurationProperties;
import org.springframework.boot.context.properties.bind.DefaultValue;

/**
 * Which channel each sign-in client is. The BFF reads the {@code azp} (or {@code client_id}) of the customer's verified token and
 * looks it up here; the channel is never read from the request. A client that is not listed cannot start a payment.
 *
 * @param byClient client id to {@code MOBILE} or {@code WEB}; the bank's channel caps in payments apply by this value
 */
@ConfigurationProperties("payments-bff.channels")
public record ChannelProperties(@DefaultValue Map<String, String> byClient) {

    private static final Set<String> KNOWN = Set.of("MOBILE", "WEB");

    public ChannelProperties {
        Map<String, String> clean = new LinkedHashMap<>();
        byClient.forEach((client, channel) -> {
            String c = channel == null ? "" : channel.trim().toUpperCase(Locale.ROOT);
            if (!KNOWN.contains(c)) {
                throw new IllegalArgumentException("payments-bff.channels.by-client." + client + " must be MOBILE or WEB");
            }
            clean.put(client, c);
        });
        byClient = Map.copyOf(clean);
    }
}
