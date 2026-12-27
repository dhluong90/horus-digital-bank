package com.horus.bap.payments.config;

import java.time.Duration;
import org.springframework.boot.context.properties.ConfigurationProperties;
import org.springframework.boot.context.properties.bind.DefaultValue;

/**
 * How long an operator block on one customer runs without approval (D-151).
 *
 * @param lapse the end time of a block that asks for none, and the longest one may ask for; {@code operatorBlocks.lapseHours} of the bank
 *     profile. At most 72 hours: a longer value stops the service from starting
 */
@ConfigurationProperties("payments.block")
record BlockProperties(@DefaultValue("PT24H") Duration lapse) {

    static final Duration MOST = Duration.ofHours(72);

    BlockProperties {
        if (lapse == null || lapse.toSeconds() < 1 || lapse.compareTo(MOST) > 0) {
            throw new IllegalArgumentException("payments.block.lapse must be more than zero and at most " + MOST);
        }
    }
}
