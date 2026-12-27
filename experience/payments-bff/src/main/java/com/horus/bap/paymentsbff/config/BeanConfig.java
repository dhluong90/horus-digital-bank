package com.horus.bap.paymentsbff.config;

import com.horus.bap.paymentsbff.adapter.in.kafka.PaymentEventListener;
import com.horus.bap.paymentsbff.adapter.out.iam.RestIamStepUp;
import com.horus.bap.paymentsbff.adapter.out.paymentprocess.RestPaymentProcess;
import com.horus.bap.paymentsbff.adapter.out.customer.RestPayeeDirectory;
import com.horus.bap.paymentsbff.adapter.out.payments.RestPaymentsGateway;
import com.horus.bap.paymentsbff.adapter.out.payments.RestProxyRegistrationsGateway;
import com.horus.bap.paymentsbff.application.port.in.ProxyRegistrationsUseCase;
import com.horus.bap.paymentsbff.application.port.out.ProxyRegistrationsGateway;
import com.horus.bap.paymentsbff.application.service.ProxyRegistrationsService;
import com.horus.bap.paymentsbff.application.port.in.LookupsUseCase;
import com.horus.bap.paymentsbff.application.port.in.PayeesUseCase;
import com.horus.bap.paymentsbff.application.port.out.PayeeDirectory;
import com.horus.bap.paymentsbff.application.port.out.PaymentsGateway;
import com.horus.bap.paymentsbff.application.service.LookupsService;
import com.horus.bap.paymentsbff.application.service.PayeesService;
import com.horus.bap.paymentsbff.application.port.in.StepUps;
import com.horus.bap.paymentsbff.application.port.out.StepUpGateway;
import com.horus.bap.paymentsbff.application.service.StepUpService;
import com.horus.bap.paymentsbff.application.port.in.PaymentUpdates;
import com.horus.bap.paymentsbff.application.port.in.PaymentsUseCase;
import com.horus.bap.paymentsbff.application.port.out.PaymentProcess;
import com.horus.bap.paymentsbff.application.service.PaymentUpdateHub;
import com.horus.bap.paymentsbff.application.service.PaymentsService;
import com.horus.bap.commons.web.ServiceTokenLimits;
import com.horus.bap.commons.web.ServiceTokenProvider;
import org.springframework.boot.context.properties.EnableConfigurationProperties;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.core.env.Environment;
import org.springframework.http.client.JdkClientHttpRequestFactory;
import org.springframework.scheduling.annotation.EnableScheduling;
import org.springframework.web.client.RestClient;
import tools.jackson.databind.ObjectMapper;

@Configuration
@EnableScheduling
@EnableConfigurationProperties({TokenExchangeProperties.class, ProcessProperties.class, IamProperties.class, StepUpRateLimitProperties.class, ChannelProperties.class, DeviceProperties.class, MethodsProperties.class, WordingProperties.class})
class BeanConfig {

    @Bean
    ServiceTokenProvider serviceTokens(ProcessProperties props, java.time.Clock clock, Environment env) {
        return new ServiceTokenProvider(props.tokenUri(), props.clientId(), props.clientSecret(), RestClient.builder(), clock,
                ServiceTokenLimits.from(env));
    }

    @Bean
    java.time.Clock clock() {
        return java.time.Clock.systemUTC();
    }

    private static RestClient client(String baseUrl, ProcessProperties props) {
        // HTTP/1.1 only: the JDK client otherwise offers an h2c upgrade on POST bodies, which some servers answer with RST_STREAM.
        var factory = new JdkClientHttpRequestFactory(
                java.net.http.HttpClient.newBuilder().version(java.net.http.HttpClient.Version.HTTP_1_1).build());
        factory.setReadTimeout(props.readTimeout());
        return RestClient.builder().baseUrl(baseUrl).requestFactory(factory).build();
    }

    /** The only client for the payments service: every state in its answers is the one the customer may see (#661). */
    private static RestClient paymentsClient(ProcessProperties props) {
        return client(props.paymentsUrl(), props).mutate()
                .requestInterceptor(new com.horus.bap.paymentsbff.adapter.out.payments.CustomerStateInterceptor()).build();
    }

    @Bean
    com.horus.bap.paymentsbff.application.port.out.TokenExchange tokenExchange(ProcessProperties props, TokenExchangeProperties exchange, ObjectMapper json) {
        // No retry and no cache (ADR-0011): one try, 1 s to connect, 2 s to answer.
        var factory = new JdkClientHttpRequestFactory(java.net.http.HttpClient.newBuilder().version(java.net.http.HttpClient.Version.HTTP_1_1)
                .connectTimeout(exchange.connectTimeout()).build());
        factory.setReadTimeout(exchange.readTimeout());
        return new com.horus.bap.paymentsbff.adapter.out.keycloak.KeycloakTokenExchange(RestClient.builder().requestFactory(factory).build(), json,
                props.tokenUri(), props.clientId(), props.clientSecret(), exchange.audience(), exchange.scope());
    }

    @Bean
    PaymentProcess paymentProcess(ProcessProperties props, ObjectMapper json, ServiceTokenProvider tokens,
                                  com.horus.bap.paymentsbff.application.port.out.TokenExchange exchange, TokenExchangeProperties exchangeProps, ChannelProperties channels, MethodsProperties methods) {
        return new RestPaymentProcess(client(props.url(), props), json, tokens, exchange, exchangeProps.retryAfterSeconds(), channels.byClient(), exchangeProps.duplicateAnswerScope(),
                exchangeProps.heldReadScope(), methods.proxyPaymentTypes());
    }

    @Bean
    com.horus.bap.paymentsbff.application.port.in.MethodsUseCase methodsUseCase(PaymentsGateway payments, MethodsProperties methods) {
        return new com.horus.bap.paymentsbff.application.service.MethodsService(payments, methods.channelTypes());
    }

    @Bean
    PaymentsGateway paymentsGateway(ProcessProperties props, ObjectMapper json, ServiceTokenProvider tokens) {
        return new RestPaymentsGateway(paymentsClient(props), json, tokens);
    }

    @Bean
    PayeeDirectory payeeDirectory(ProcessProperties props, ObjectMapper json, ServiceTokenProvider tokens) {
        return new RestPayeeDirectory(client(props.customerUrl(), props), json, tokens);
    }

    @Bean
    com.horus.bap.paymentsbff.application.port.in.BillersUseCase billersUseCase(PaymentsGateway payments) {
        return new com.horus.bap.paymentsbff.application.service.BillersService(payments);
    }

    @Bean
    LookupsUseCase lookupsUseCase(PaymentsGateway payments) {
        return new LookupsService(payments);
    }

    @Bean
    PayeesUseCase payeesUseCase(PayeeDirectory directory, PaymentsGateway payments, StepUpRateLimitProperties p, java.time.Clock clock) {
        // Its own window: payee changes do not use up the customer's budget for confirming a payment, and the other way round.
        return new PayeesService(directory, payments, new com.horus.bap.paymentsbff.application.service.StepUpRateLimiter(p.maxRequests(), p.window(), clock));
    }

    @Bean
    StepUpGateway stepUpGateway(IamProperties props, ObjectMapper json, ServiceTokenProvider tokens) {
        var factory = new JdkClientHttpRequestFactory(
                java.net.http.HttpClient.newBuilder().version(java.net.http.HttpClient.Version.HTTP_1_1).build());
        factory.setReadTimeout(props.readTimeout());
        return new RestIamStepUp(RestClient.builder().baseUrl(props.url()).requestFactory(factory).build(), json, tokens);
    }

    @Bean
    StepUps stepUps(StepUpGateway iam, PaymentProcess process, IamProperties props,
                    com.horus.bap.paymentsbff.application.port.out.MoneyLocksGateway moneyLocks) {
        return new StepUpService(iam, process, props.orderSignAction(), props.payeeKeys(), moneyLocks, props.moneyLockUnlockAction());
    }

    @Bean
    com.horus.bap.paymentsbff.application.service.StepUpRateLimiter stepUpRateLimiter(StepUpRateLimitProperties p, java.time.Clock clock) {
        return new com.horus.bap.paymentsbff.application.service.StepUpRateLimiter(p.maxRequests(), p.window(), clock);
    }

    @Bean
    PaymentsUseCase paymentsUseCase(PaymentProcess process, com.horus.bap.paymentsbff.application.service.StepUpRateLimiter limiter,
                                    com.horus.bap.paymentsbff.application.port.out.CustomerContacts contacts,
                                    PaymentsGateway paymentsGateway) {
        return new PaymentsService(process, limiter, contacts, paymentsGateway);
    }

    @Bean
    com.horus.bap.paymentsbff.application.port.out.CustomerContacts customerContacts(ProcessProperties props, ObjectMapper json,
                                                                                      ServiceTokenProvider tokens) {
        return new com.horus.bap.paymentsbff.adapter.out.customer.RestCustomerContacts(client(props.customerUrl(), props), tokens);
    }

    @Bean
    ProxyRegistrationsGateway proxyRegistrationsGateway(ProcessProperties props, ObjectMapper json, ServiceTokenProvider tokens) {
        return new RestProxyRegistrationsGateway(paymentsClient(props), json, tokens);
    }

    @Bean
    ProxyRegistrationsUseCase proxyRegistrationsUseCase(ProxyRegistrationsGateway gateway,
                                                        com.horus.bap.paymentsbff.application.service.StepUpRateLimiter limiter) {
        return new ProxyRegistrationsService(gateway, limiter);
    }

    @Bean
    com.horus.bap.paymentsbff.application.port.out.DirectDebitsGateway directDebitsGateway(ProcessProperties props, ObjectMapper json,
                                                                                            ServiceTokenProvider tokens) {
        return new com.horus.bap.paymentsbff.adapter.out.payments.RestDirectDebitsGateway(paymentsClient(props), json, tokens);
    }

    @Bean
    com.horus.bap.paymentsbff.application.port.in.DirectDebitsUseCase directDebitsUseCase(
            com.horus.bap.paymentsbff.application.port.out.DirectDebitsGateway gateway,
            com.horus.bap.paymentsbff.application.service.StepUpRateLimiter limiter) {
        return new com.horus.bap.paymentsbff.application.service.DirectDebitsService(gateway, limiter);
    }

    @Bean
    com.horus.bap.paymentsbff.application.port.out.ScheduledPaymentsGateway scheduledPaymentsGateway(ProcessProperties props, ObjectMapper json,
                                                                                                       ServiceTokenProvider tokens) {
        return new com.horus.bap.paymentsbff.adapter.out.payments.RestScheduledPaymentsGateway(paymentsClient(props), json, tokens);
    }

    @Bean
    com.horus.bap.paymentsbff.application.port.out.OverseasGateway overseasGateway(ProcessProperties props, ObjectMapper json,
                                                                                    ServiceTokenProvider tokens) {
        return new com.horus.bap.paymentsbff.adapter.out.payments.RestOverseasGateway(paymentsClient(props), json, tokens);
    }

    @Bean
    com.horus.bap.paymentsbff.application.port.in.ScheduledPaymentsUseCase scheduledPaymentsUseCase(
            com.horus.bap.paymentsbff.application.port.out.ScheduledPaymentsGateway gateway) {
        return new com.horus.bap.paymentsbff.application.service.ScheduledPaymentsService(gateway);
    }

    @Bean
    com.horus.bap.paymentsbff.application.port.out.MoneyLocksGateway moneyLocksGateway(ProcessProperties props, ObjectMapper json,
                                                                                         ServiceTokenProvider tokens) {
        return new com.horus.bap.paymentsbff.adapter.out.payments.RestMoneyLocksGateway(paymentsClient(props), json, tokens);
    }

    @Bean
    com.horus.bap.paymentsbff.application.port.in.MoneyLocksUseCase moneyLocksUseCase(
            com.horus.bap.paymentsbff.application.port.out.MoneyLocksGateway gateway,
            com.horus.bap.paymentsbff.application.service.StepUpRateLimiter limiter) {
        return new com.horus.bap.paymentsbff.application.service.MoneyLocksService(gateway, limiter);
    }

    @Bean
    com.horus.bap.paymentsbff.application.port.out.ActivityGateway activityGateway(ProcessProperties props, ObjectMapper json,
                                                                                    ServiceTokenProvider tokens) {
        return new com.horus.bap.paymentsbff.adapter.out.payments.RestActivityGateway(paymentsClient(props), json, tokens);
    }

    @Bean
    com.horus.bap.paymentsbff.application.port.out.CustomerLimitsGateway customerLimitsGateway(ProcessProperties props, ObjectMapper json,
                                                                                                ServiceTokenProvider tokens) {
        return new com.horus.bap.paymentsbff.adapter.out.payments.RestCustomerLimitsGateway(paymentsClient(props), json, tokens);
    }

    @Bean
    com.horus.bap.paymentsbff.application.port.in.CustomerLimitsUseCase customerLimitsUseCase(
            com.horus.bap.paymentsbff.application.port.out.CustomerLimitsGateway gateway,
            com.horus.bap.paymentsbff.application.service.StepUpRateLimiter limiter) {
        return new com.horus.bap.paymentsbff.application.service.CustomerLimitsService(gateway, limiter);
    }

    @Bean
    PaymentUpdates paymentUpdates() {
        return new PaymentUpdateHub();
    }

    @Bean
    PaymentEventListener paymentEventListener(ObjectMapper json, PaymentUpdates updates, PaymentProcess process, MethodsProperties methods) {
        return new PaymentEventListener(json, updates, process, new com.horus.bap.paymentsbff.domain.model.PaymentTypes(methods.proxyPaymentTypes()));
    }
}
