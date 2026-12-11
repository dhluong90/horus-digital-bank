package com.horus.bap.paymentprocess;

import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import com.horus.bap.commons.web.HorusSecurityProperties;
import com.horus.bap.commons.web.TokenValidators;
import com.nimbusds.jose.JOSEObjectType;
import com.nimbusds.jose.JWSAlgorithm;
import com.nimbusds.jose.JWSHeader;
import com.nimbusds.jose.crypto.RSASSASigner;
import com.nimbusds.jwt.JWTClaimsSet;
import com.nimbusds.jwt.SignedJWT;
import java.security.KeyPair;
import java.security.KeyPairGenerator;
import java.security.interfaces.RSAPrivateKey;
import java.security.interfaces.RSAPublicKey;
import java.time.Instant;
import java.util.Date;
import java.util.List;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.test.context.TestConfiguration;
import org.springframework.boot.webmvc.test.autoconfigure.AutoConfigureMockMvc;
import org.springframework.context.annotation.Bean;
import org.springframework.http.MediaType;
import org.springframework.security.oauth2.jwt.JwtDecoder;
import org.springframework.security.oauth2.jwt.NimbusJwtDecoder;
import org.springframework.test.context.ActiveProfiles;
import org.springframework.test.context.DynamicPropertyRegistry;
import org.springframework.test.context.DynamicPropertySource;
import org.springframework.test.web.servlet.MockMvc;
import org.testcontainers.postgresql.PostgreSQLContainer;

/**
 * Customer tokens and service tokens are not interchangeable (#48). Tokens are signed with a real key and checked by the
 * real decoder rules and the real security chain: Alice's customer token, issued to the customer-bff client for the BFF
 * audiences, must not start a process or call the payment API; the payments-bff service token may.
 */
@SpringBootTest(properties = {"payment-process.downstream.payments-url=http://unused",
        "horus.bpm.processes.jobs.poll-interval=100ms"})
@ActiveProfiles("dev")
@AutoConfigureMockMvc
class TokenSeparationTest {

    static final PostgreSQLContainer POSTGRES = new PostgreSQLContainer("postgres:17-alpine");
    static final KeyPair KEYS = keys();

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
    static class Decoder {
        @Bean
        JwtDecoder jwtDecoder(HorusSecurityProperties props) {
            NimbusJwtDecoder decoder = NimbusJwtDecoder.withPublicKey((RSAPublicKey) KEYS.getPublic()).build();
            decoder.setJwtValidator(TokenValidators.of(null, props.audience(), props.allowedClients()));
            return decoder;
        }
    }

    @Autowired MockMvc mvc;

    static KeyPair keys() {
        try {
            KeyPairGenerator g = KeyPairGenerator.getInstance("RSA");
            g.initialize(2048);
            return g.generateKeyPair();
        } catch (java.security.GeneralSecurityException e) {
            throw new IllegalStateException(e);
        }
    }

    static String token(String azp, List<String> audience, String scope) throws Exception {
        JWTClaimsSet claims = new JWTClaimsSet.Builder().subject("u-alice").audience(audience).claim("azp", azp).claim("scope", scope)
                .claim("tenant_id", "bank-a").claim("customer_id", "C-1001")
                .expirationTime(Date.from(Instant.now().plusSeconds(300))).build();
        SignedJWT jwt = new SignedJWT(new JWSHeader.Builder(JWSAlgorithm.RS256).type(JOSEObjectType.JWT).build(), claims);
        jwt.sign(new RSASSASigner((RSAPrivateKey) KEYS.getPrivate()));
        return "Bearer " + jwt.serialize();
    }

    /** What Keycloak issues to Alice through the customer-bff client: BFF audiences, customer scopes. */
    static String aliceCustomerToken() throws Exception {
        return token("customer-bff", List.of("customer-bff", "payments-bff"), "openid payments:write payments:read accounts:read");
    }

    static String bffServiceToken() throws Exception {
        return token("payments-bff-svc", List.of("payment-process"), "svc:payment.start svc:payment.read svc:on-behalf");
    }

    @Test
    void aCustomerTokenCannotReachTheEngineApi() throws Exception {
        mvc.perform(get("/api/bpm/processes/v1/instances").header("Authorization", aliceCustomerToken())).andExpect(status().isUnauthorized());
        mvc.perform(post("/api/bpm/processes/v1/instances").header("Authorization", aliceCustomerToken())
                .contentType(MediaType.APPLICATION_JSON).content("{}")).andExpect(status().isUnauthorized());
    }

    @Test
    void aCustomerTokenCannotStartOrReadAPayment() throws Exception {
        mvc.perform(post("/process/v1/payments").header("Authorization", aliceCustomerToken()).header("Idempotency-Key", "k-1")
                .contentType(MediaType.APPLICATION_JSON).content("{}")).andExpect(status().isUnauthorized());
        mvc.perform(get("/process/v1/payments/pmt_x").header("Authorization", aliceCustomerToken())).andExpect(status().isUnauthorized());
    }

    @Test
    void aCustomerTokenWithTheRightAudienceButTheWrongClientIsStillRefused() throws Exception {
        String stolen = token("customer-bff", List.of("payment-process"), "svc:payment.start svc:payment.read");
        mvc.perform(get("/api/bpm/processes/v1/instances").header("Authorization", stolen)).andExpect(status().isUnauthorized());
    }

    @Test
    void theBffServiceTokenMayReadTheEngineApiAndTheCallerIsTheCustomerInTheHeader() throws Exception {
        mvc.perform(get("/api/bpm/processes/v1/instances").header("Authorization", bffServiceToken())).andExpect(status().isOk());
        mvc.perform(get("/process/v1/payments/pmt_unknown").header("Authorization", bffServiceToken())
                .header("X-Tenant-Id", "bank-a").header("X-Customer-Id", "C-1001")).andExpect(status().isNotFound());
    }

    @Test
    void serviceTokenWithMismatchedTenantHeaderIsRefusedWithProblemBody() throws Exception {
        mvc.perform(get("/process/v1/payments/pmt_unknown").header("Authorization", bffServiceToken())
                        .header("X-Tenant-Id", "bank-b").header("X-Customer-Id", "C-1001"))
                .andExpect(status().isForbidden())
                .andExpect(org.springframework.test.web.servlet.result.MockMvcResultMatchers.content()
                        .contentTypeCompatibleWith(MediaType.APPLICATION_PROBLEM_JSON))
                .andExpect(org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath("$.code")
                        .value("TENANT_FORBIDDEN"));
    }

    @Test
    void aServiceTokenWithoutTheStartScopeCannotStartAPayment() throws Exception {
        String readOnly = token("payments-bff-svc", List.of("payment-process"), "svc:payment.read");
        mvc.perform(post("/process/v1/payments").header("Authorization", readOnly).header("Idempotency-Key", "k-2")
                .contentType(MediaType.APPLICATION_JSON).content("{}")).andExpect(status().isForbidden());
    }

    @Test
    void theUnmaskedCreditorNeedsItsOwnScope() throws Exception {
        mvc.perform(get("/process/v1/payments/pmt_unknown/creditor").header("Authorization", bffServiceToken())
                .header("X-Tenant-Id", "bank-a").header("X-Customer-Id", "C-1001")).andExpect(status().isForbidden());
        String withScope = token("payments-bff-svc", List.of("payment-process"), "svc:payment.read svc:payment.creditor.read svc:on-behalf");
        mvc.perform(get("/process/v1/payments/pmt_unknown/creditor").header("Authorization", withScope)
                .header("X-Tenant-Id", "bank-a").header("X-Customer-Id", "C-1001")).andExpect(status().isNotFound());
    }
}
