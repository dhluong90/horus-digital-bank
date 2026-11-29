package com.horus.bap.paymentprocess.adapter.out.http;

import jakarta.validation.constraints.NotBlank;
import java.time.Duration;
import org.springframework.boot.context.properties.ConfigurationProperties;
import org.springframework.boot.context.properties.bind.ConstructorBinding;
import org.springframework.boot.context.properties.bind.DefaultValue;
import org.springframework.validation.annotation.Validated;

/**
 * Where payment-process calls the payments, ledger, customer, and screening services, and how it signs in to them. When
 * no token URI is set no Authorization header is sent (tests, or a mesh that authenticates calls itself).
 *
 * @param paymentsUrl    base URL of the payments service
 * @param ledgerUrl      base URL of the ledger service
 * @param customerUrl    base URL of the customer service
 * @param screeningUrl   base URL of the screening adapter
 * @param tokenUri       OIDC token endpoint for the client-credentials call; blank turns service sign-in off
 * @param clientId       client id of the calling service
 * @param clientSecret   client secret; set it from the environment, never in a file
 * @param connectTimeout time to open a connection
 * @param readTimeout    time to wait for an answer
 */
@Validated
@ConfigurationProperties("payment-process.downstream")
public record DownstreamProperties(@NotBlank String paymentsUrl, @NotBlank String ledgerUrl,
                                   @DefaultValue("http://localhost:8086") @NotBlank String customerUrl,
                                   @DefaultValue("http://localhost:9092") @NotBlank String screeningUrl,
                                   String tokenUri,
                                   @DefaultValue("payment-process-svc") String clientId, String clientSecret,
                                   @DefaultValue("2s") Duration connectTimeout, @DefaultValue("10s") Duration readTimeout) {

    @ConstructorBinding
    public DownstreamProperties {
    }

    public DownstreamProperties(String paymentsUrl, String ledgerUrl, String customerUrl,
                                String tokenUri, String clientId, String clientSecret,
                                Duration connectTimeout, Duration readTimeout) {
        this(paymentsUrl, ledgerUrl, customerUrl, "http://localhost:9092", tokenUri, clientId, clientSecret,
                connectTimeout, readTimeout);
    }
}
