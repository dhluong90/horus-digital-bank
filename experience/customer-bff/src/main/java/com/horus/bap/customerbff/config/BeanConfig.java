package com.horus.bap.customerbff.config;

import com.horus.bap.commons.session.SessionRefresher;
import com.horus.bap.commons.session.SessionStore;
import com.horus.bap.commons.web.ServiceTokenLimits;
import com.horus.bap.commons.web.ServiceTokenProvider;
import com.horus.bap.customerbff.adapter.out.identity.KeycloakIdentityProvider;
import com.horus.bap.customerbff.adapter.out.identity.KeycloakProperties;
import com.horus.bap.customerbff.adapter.out.customer.RestCustomerAccounts;
import com.horus.bap.customerbff.adapter.out.payments.RestAccountBalances;
import com.horus.bap.customerbff.adapter.out.session.KeycloakSessionRefresher;
import com.horus.bap.customerbff.adapter.out.session.RedisSessionAdapter;
import com.horus.bap.customerbff.application.port.in.AccountsUseCase;
import com.horus.bap.customerbff.application.port.in.SessionUseCase;
import com.horus.bap.customerbff.application.port.out.AccountBalances;
import com.horus.bap.customerbff.application.port.out.CustomerAccounts;
import com.horus.bap.customerbff.application.port.out.IdentityProvider;
import com.horus.bap.customerbff.application.port.out.SessionPort;
import com.horus.bap.customerbff.application.service.AccountsService;
import com.horus.bap.customerbff.application.service.SessionService;
import com.horus.bap.customerbff.domain.model.AccountNaming;
import java.time.Clock;
import java.time.Duration;
import org.springframework.boot.context.properties.EnableConfigurationProperties;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.core.env.Environment;
import org.springframework.http.client.JdkClientHttpRequestFactory;
import org.springframework.security.oauth2.jwt.JwtDecoder;
import org.springframework.web.client.RestClient;

@Configuration
@EnableConfigurationProperties({KeycloakProperties.class, DownstreamProperties.class})
class BeanConfig {

    @Bean
    Clock clock() {
        return Clock.systemUTC();
    }

    @Bean
    IdentityProvider identityProvider(KeycloakProperties props, JwtDecoder decoder, Clock clock) {
        return new KeycloakIdentityProvider(RestClient.builder().build(), decoder, props, clock);
    }

    @Bean
    SessionRefresher sessionRefresher(IdentityProvider identity, SessionStore store) {
        return new KeycloakSessionRefresher(identity, store);
    }

    @Bean
    SessionPort sessionPort(SessionStore store) {
        return new RedisSessionAdapter(store);
    }

    @Bean
    ServiceTokenProvider serviceTokens(DownstreamProperties props, Clock clock, Environment env) {
        var auth = props.serviceAuth();
        return new ServiceTokenProvider(auth.tokenUri(), auth.clientId(), auth.clientSecret(), RestClient.builder(), clock,
                ServiceTokenLimits.from(env));
    }

    @Bean
    CustomerAccounts customerAccounts(DownstreamProperties props, ServiceTokenProvider tokens) {
        return new RestCustomerAccounts(client(props.customer()), tokens);
    }

    @Bean
    AccountBalances accountBalances(DownstreamProperties props, ServiceTokenProvider tokens) {
        return new RestAccountBalances(client(props.payments()), tokens);
    }

    @Bean
    AccountNaming accountNaming(DownstreamProperties props) {
        var a = props.accounts();
        return new AccountNaming(a.productNames(), a.maskedDigits(), a.checkDigitSuffix());
    }

    private static RestClient client(DownstreamProperties.Endpoint endpoint) {
        var factory = new JdkClientHttpRequestFactory();
        factory.setReadTimeout(endpoint.readTimeout());
        return RestClient.builder().baseUrl(endpoint.url()).requestFactory(factory).build();
    }

    @Bean
    SessionUseCase sessionUseCase(IdentityProvider identity, SessionPort sessions) {
        return new SessionService(identity, sessions);
    }

    @Bean
    AccountsUseCase accountsUseCase(CustomerAccounts customers, AccountBalances balances, AccountNaming naming) {
        return new AccountsService(customers, balances, naming);
    }
}
