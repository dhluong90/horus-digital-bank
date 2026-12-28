package com.horus.bap.commons.web;

import java.time.Duration;
import org.springframework.boot.context.properties.bind.Binder;
import org.springframework.boot.context.properties.bind.DefaultValue;
import org.springframework.core.env.Environment;

/**
 * How long {@link ServiceTokenProvider} waits for the token endpoint. Every service reads the same two settings:
 * {@code horus.service-token.connect-timeout} and {@code horus.service-token.read-timeout}
 * ({@code HORUS_SERVICE_TOKEN_CONNECT_TIMEOUT}, {@code HORUS_SERVICE_TOKEN_READ_TIMEOUT}).
 *
 * @param connectTimeout time to open the connection
 * @param readTimeout time to wait for the answer
 */
public record ServiceTokenLimits(@DefaultValue("PT1S") Duration connectTimeout, @DefaultValue("PT3S") Duration readTimeout) {

    public static final ServiceTokenLimits DEFAULT = new ServiceTokenLimits(Duration.ofSeconds(1), Duration.ofSeconds(3));

    public ServiceTokenLimits {
        if (!connectTimeout.isPositive() || !readTimeout.isPositive()) {
            throw new IllegalArgumentException("horus.service-token: both timeouts must be more than zero");
        }
    }

    public static ServiceTokenLimits from(Environment environment) {
        return Binder.get(environment).bindOrCreate("horus.service-token", ServiceTokenLimits.class);
    }
}
