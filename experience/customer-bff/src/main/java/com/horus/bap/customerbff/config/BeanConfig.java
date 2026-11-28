package com.horus.bap.customerbff.config;

import com.horus.bap.commons.session.SessionRefresher;
import com.horus.bap.commons.session.SessionStore;
import com.horus.bap.commons.web.ServiceTokenProvider;
import com.horus.bap.customerbff.adapter.out.identity.KeycloakIdentityProvider;
import com.horus.bap.customerbff.adapter.out.identity.KeycloakProperties;
import com.horus.bap.customerbff.adapter.out.ledger.RestLedgerAccounts;
import com.horus.bap.customerbff.adapter.out.session.KeycloakSessionRefresher;
import com.horus.bap.customerbff.adapter.out.session.RedisSessionAdapter;
import com.horus.bap.customerbff.application.port.in.AccountsUseCase;
import com.horus.bap.customerbff.application.port.in.SessionUseCase;
import com.horus.bap.customerbff.application.port.out.IdentityProvider;
import com.horus.bap.customerbff.application.port.out.LedgerAccounts;
import com.horus.bap.customerbff.application.port.out.SessionPort;
import com.horus.bap.customerbff.application.service.AccountsService;
import com.horus.bap.customerbff.application.service.SessionService;
import java.time.Clock;
import java.time.Duration;
import org.springframework.boot.context.properties.EnableConfigurationProperties;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.http.client.JdkClientHttpRequestFactory;
import org.springframework.security.oauth2.jwt.JwtDecoder;
import org.springframework.web.client.RestClient;

@Configuration
@EnableConfigurationProperties({KeycloakProperties.class, LedgerProperties.class})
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
    ServiceTokenProvider serviceTokens(LedgerProperties props, Clock clock) {
        return new ServiceTokenProvider(props.tokenUri(), props.clientId(), props.clientSecret(), RestClient.builder(), clock);
    }

    @Bean
    LedgerAccounts ledgerAccounts(LedgerProperties props, ServiceTokenProvider tokens) {
        var factory = new JdkClientHttpRequestFactory();
        factory.setReadTimeout(props.readTimeout());
        return new RestLedgerAccounts(RestClient.builder().baseUrl(props.url()).requestFactory(factory).build(), tokens);
    }

    @Bean
    SessionUseCase sessionUseCase(IdentityProvider identity, SessionPort sessions) {
        return new SessionService(identity, sessions);
    }

    @Bean
    AccountsUseCase accountsUseCase(LedgerAccounts ledger) {
        return new AccountsService(ledger);
    }
}
