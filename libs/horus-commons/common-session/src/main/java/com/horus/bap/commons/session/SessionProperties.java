package com.horus.bap.commons.session;

import jakarta.validation.constraints.NotBlank;
import java.time.Duration;
import org.springframework.boot.context.properties.ConfigurationProperties;
import org.springframework.boot.context.properties.bind.DefaultValue;
import org.springframework.validation.annotation.Validated;

/**
 * @param cookieName    name of the session cookie; the edge looks for the same name
 * @param keyPrefix     prefix of the Redis keys; customer-bff writes them, payments-bff only reads
 * @param idleTimeout   how long a session lives without use; every read renews it
 * @param refreshMargin how long before the access token expires customer-bff renews it with the refresh token
 * @param cookieSecure  whether the cookie is sent over https only; leave true outside a laptop demo over plain http
 */
@Validated
@ConfigurationProperties("horus.session")
public record SessionProperties(@NotBlank @DefaultValue("hb_session") String cookieName,
                                @NotBlank @DefaultValue("sess:") String keyPrefix,
                                @DefaultValue("30m") Duration idleTimeout,
                                @DefaultValue("2m") Duration refreshMargin,
                                @DefaultValue("false") boolean cookieSecure) {
}
