package com.horus.bap.customerbff.config;

import jakarta.validation.constraints.NotBlank;
import java.time.Duration;
import org.springframework.boot.context.properties.ConfigurationProperties;
import org.springframework.boot.context.properties.bind.DefaultValue;
import org.springframework.validation.annotation.Validated;

/**
 * @param url         base URL of the ledger service
 * @param readTimeout how long to wait for the ledger, which waits for the bank core
 */
@Validated
@ConfigurationProperties("customer-bff.ledger")
public record LedgerProperties(@NotBlank String url, @DefaultValue("8s") Duration readTimeout) {
}
