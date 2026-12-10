package com.horus.bap.customerbff.config;

import jakarta.validation.Valid;
import jakarta.validation.constraints.Min;
import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.NotNull;
import java.time.Duration;
import java.util.Map;
import org.springframework.boot.context.properties.ConfigurationProperties;
import org.springframework.boot.context.properties.bind.DefaultValue;
import org.springframework.validation.annotation.Validated;

/**
 * The services customer-bff reads accounts from (D-098), and how accounts are named on screen.
 *
 * @param customer    the customer service: the account list from the customer's account relationships
 * @param payments    the payments service: the balances, which it reads from the bank's core
 * @param serviceAuth client-credentials sign-in for both calls; the customer's token is never passed on (#48)
 * @param accounts    how an account is named and masked
 */
@Validated
@ConfigurationProperties("customer-bff")
public record DownstreamProperties(@Valid @NotNull Endpoint customer, @Valid @NotNull Endpoint payments,
                                   @Valid @NotNull @DefaultValue ServiceAuth serviceAuth,
                                   @Valid @NotNull @DefaultValue Accounts accounts) {

    /**
     * @param url         base URL of the service
     * @param readTimeout how long to wait for an answer; payments waits for the bank's core
     */
    public record Endpoint(@NotBlank String url, @NotNull @DefaultValue("8s") Duration readTimeout) {
    }

    /**
     * @param tokenUri     OIDC token endpoint; blank turns service sign-in off (tests)
     * @param clientId     the service client, holding svc:customer.read, svc:payments.balances.read and svc:on-behalf
     * @param clientSecret the client secret; set it from the environment, never in a file
     */
    public record ServiceAuth(String tokenUri, @DefaultValue("customer-bff-svc") String clientId, String clientSecret) {
    }

    /**
     * @param productNames     core product code to the account name the customer sees; an unlisted code is shown as it is
     * @param maskedDigits     how many trailing digits of the account number are shown
     * @param checkDigitSuffix true when the last hyphen-separated part of the core id is a check digit, not shown
     */
    public record Accounts(@NotNull @DefaultValue Map<String, String> productNames, @Min(1) @DefaultValue("4") int maskedDigits,
                           @DefaultValue("true") boolean checkDigitSuffix) {
    }
}
