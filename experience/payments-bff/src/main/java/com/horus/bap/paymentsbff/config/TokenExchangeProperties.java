package com.horus.bap.paymentsbff.config;

import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.NotNull;
import java.time.Duration;
import org.springframework.boot.context.properties.ConfigurationProperties;
import org.springframework.boot.context.properties.bind.DefaultValue;
import org.springframework.validation.annotation.Validated;

/**
 * The token exchange of the start call (ADR-0011). The endpoint and the client are those of {@code payments-bff.process}.
 *
 * @param audience       the service the exchanged token is for
 * @param scope          the scopes asked for: the optional start scope and {@code tenant}, which puts the customer's id and tenant in the token
 * @param duplicateAnswerScope the scopes asked for on the answer to the repeat-payment warning (#303)
 * @param heldReadScope the scopes asked for on the read of the customer's held payments (#304); the customer comes from the token
 * @param connectTimeout how long to wait to reach the identity provider
 * @param readTimeout    how long to wait for its answer
 * @param retryAfterSeconds what the app is told when the identity provider is down
 */
@Validated
@ConfigurationProperties("payments-bff.token-exchange")
public record TokenExchangeProperties(@NotBlank @DefaultValue("payment-process") String audience,
                                      @NotBlank @DefaultValue("svc:payment.start tenant") String scope,
                                      @NotBlank @DefaultValue("svc:payment.duplicate-answer tenant") String duplicateAnswerScope,
                                      @NotBlank @DefaultValue("svc:payment.read tenant") String heldReadScope,
                                      @NotNull @DefaultValue("1s") Duration connectTimeout,
                                      @NotNull @DefaultValue("2s") Duration readTimeout,
                                      @DefaultValue("2") int retryAfterSeconds) {
}
