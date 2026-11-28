package com.horus.bap.paymentsbff.config;

import jakarta.validation.constraints.NotBlank;
import java.time.Duration;
import org.springframework.boot.context.properties.ConfigurationProperties;
import org.springframework.boot.context.properties.bind.DefaultValue;
import org.springframework.validation.annotation.Validated;

/**
 * @param url         base URL of payment-process
 * @param tokenUri    OIDC token endpoint for this service's client-credentials sign-in; blank turns it off (tests)
 * @param clientId    the service client of payments-bff, holding svc:payment.start, svc:payment.read and svc:on-behalf
 * @param clientSecret the client secret; set it from the environment, never in a file
 * @param readTimeout how long to wait for payment-process; it answers 202 after recording the command, so this stays short
 */
@Validated
@ConfigurationProperties("payments-bff.process")
public record ProcessProperties(@NotBlank String url, String tokenUri, @DefaultValue("payments-bff-svc") String clientId,
                                String clientSecret, @DefaultValue("5s") Duration readTimeout) {
}
