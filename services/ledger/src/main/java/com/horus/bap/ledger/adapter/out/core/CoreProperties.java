package com.horus.bap.ledger.adapter.out.core;

import java.time.Duration;
import jakarta.validation.constraints.NotBlank;
import org.springframework.boot.context.properties.ConfigurationProperties;
import org.springframework.boot.context.properties.bind.DefaultValue;
import org.springframework.validation.annotation.Validated;

/**
 * How the ledger reaches the bank core.
 *
 * @param url            base address of the core adapter API, for example http://core-mock:9090
 * @param connectTimeout how long to wait for a connection before the core counts as down
 * @param readTimeout    how long to wait for an answer before the core counts as down
 */
@Validated
@ConfigurationProperties("ledger.core")
public record CoreProperties(@NotBlank @DefaultValue("http://localhost:9090") String url,
                             @DefaultValue("2s") Duration connectTimeout,
                             @DefaultValue("5s") Duration readTimeout) {
}
