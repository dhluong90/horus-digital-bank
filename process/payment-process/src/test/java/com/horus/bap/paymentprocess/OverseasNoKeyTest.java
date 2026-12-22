package com.horus.bap.paymentprocess;

import static org.assertj.core.api.Assertions.assertThat;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;

import com.horus.bap.commons.binding.CreditorKeys;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.test.context.TestConfiguration;
import org.springframework.boot.webmvc.test.autoconfigure.AutoConfigureMockMvc;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Primary;
import org.springframework.http.MediaType;
import org.springframework.security.core.authority.SimpleGrantedAuthority;
import org.springframework.security.oauth2.jwt.JwtDecoder;
import org.springframework.test.context.ActiveProfiles;
import org.springframework.test.context.DynamicPropertyRegistry;
import org.springframework.test.context.DynamicPropertySource;
import org.springframework.test.web.servlet.MockMvc;
import org.testcontainers.postgresql.PostgreSQLContainer;

/**
 * ADR-0014: with no binding key for the tenant, an overseas payment is refused 503 and nothing is started. There is no fallback to a plain
 * account binding, and a payment of any other type is unaffected.
 */
@SpringBootTest(properties = {"payment-process.downstream.payments-url=http://unused", "payment-process.downstream.ledger-url=http://unused"})
@ActiveProfiles("dev")
@AutoConfigureMockMvc
class OverseasNoKeyTest {

    static final PostgreSQLContainer POSTGRES = new PostgreSQLContainer("postgres:17-alpine");

    static {
        POSTGRES.start();
    }

    @DynamicPropertySource
    static void props(DynamicPropertyRegistry r) {
        r.add("spring.datasource.url", () -> POSTGRES.getJdbcUrl() + "&currentSchema=payment_process");
        r.add("spring.datasource.username", POSTGRES::getUsername);
        r.add("spring.datasource.password", POSTGRES::getPassword);
    }

    @TestConfiguration
    static class Fakes {
        @Bean
        @Primary
        FakeDownstreams fakeDownstreams() {
            return new FakeDownstreams();
        }

        @Bean
        @Primary
        CreditorKeys noKeys() {
            return CreditorKeys.none();
        }

        @Bean
        JwtDecoder jwtDecoder() {
            return token -> {
                throw new IllegalStateException("tests use the jwt() post processor");
            };
        }
    }

    @Autowired MockMvc mvc;
    @Autowired FakeDownstreams downstream;

    @Test
    void OVS_338_withNoKeyAnOverseasPaymentIsRefused503AndNothingIsStarted() throws Exception {
        String body = "{\"paymentType\":\"SG_SWIFT_OUT\",\"debtorAccountId\":\"" + FakeDownstreams.EVERYDAY + "\","
                + "\"creditorAccount\":{\"kind\":\"OVERSEAS\",\"country\":\"US\",\"beneficiary\":{\"name\":\"Jane Smith\","
                + "\"accountNumber\":\"123456789012\"},\"bank\":{\"bic\":\"CHASUS33\"},\"quoteId\":\"fxq_01JZ9K3Q7M8T3V5R4N6P2B1CFB\","
                + "\"creditAmount\":{\"currency\":\"USD\",\"amountMinor\":100000},\"chargeBearer\":\"SHA\",\"purposeCode\":\"FAMT\"},"
                + "\"instructedAmount\":{\"currency\":\"SGD\",\"amountMinor\":135000}}";
        var result = mvc.perform(post("/process/v1/payments")
                .with(ExchangedTokens.jwt("bank-a", "C-1001").authorities(new SimpleGrantedAuthority("SCOPE_svc:payment.start"),
                        new SimpleGrantedAuthority("ROLE_PAYMENT_CHANNEL")))
                .header("Idempotency-Key", "k-nokey").contentType(MediaType.APPLICATION_JSON).content(body)).andReturn();
        assertThat(result.getResponse().getStatus()).isEqualTo(503);
        assertThat(result.getResponse().getContentAsString()).doesNotContain("Jane Smith", "123456789012", "OVERSEAS1");
        assertThat(downstream.calls).isEmpty();
    }
}
