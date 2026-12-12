package com.horus.bap.paymentprocess;

import static org.assertj.core.api.Assertions.assertThat;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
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

    static final String START_BODY = "{\"paymentType\":\"INTERNAL_TRANSFER\",\"debtorAccountId\":\"100-200001-1\","
            + "\"creditorAccountId\":\"100-200002-9\",\"instructedAmount\":{\"currency\":\"SGD\",\"amountMinor\":20000}}";

    @Autowired MockMvc mvc;
    @Autowired org.springframework.jdbc.core.simple.JdbcClient jdbc;

    int refusals(String reason) {
        return jdbc.sql("SELECT count(*) FROM prc_start_token_refusal WHERE reason = :r").param("r", reason).query(Integer.class).single();
    }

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

    /** What Keycloak issues for a token exchange of Satish's token: his customer id and tenant, azp payments-bff-svc, 60 seconds. */
    static String exchangedToken(String jti, long lifetimeSeconds, String scope) throws Exception {
        Instant now = Instant.now();
        JWTClaimsSet claims = new JWTClaimsSet.Builder().jwtID(jti).subject("u-satish").audience("payment-process").claim("azp", "payments-bff-svc")
                .claim("scope", scope).claim("tenant_id", "bank-a").claim("customer_id", "C-1001").issueTime(Date.from(now))
                .expirationTime(Date.from(now.plusSeconds(lifetimeSeconds))).build();
        SignedJWT jwt = new SignedJWT(new JWSHeader.Builder(JWSAlgorithm.RS256).type(JOSEObjectType.JWT).build(), claims);
        jwt.sign(new RSASSASigner((RSAPrivateKey) KEYS.getPrivate()));
        return "Bearer " + jwt.serialize();
    }

    /** What the BFF's own client-credentials call returns when it asks for the optional scope: no customer, no jti guarantee. */
    static String serviceTokenAskingForStartScope() throws Exception {
        JWTClaimsSet claims = new JWTClaimsSet.Builder().jwtID("jti-svc").subject("service-account-payments-bff-svc").audience("payment-process")
                .claim("azp", "payments-bff-svc").claim("scope", "svc:payment.start svc:payment.read svc:on-behalf").claim("tenant_id", "bank-a")
                .issueTime(new Date()).expirationTime(Date.from(Instant.now().plusSeconds(60))).build();
        SignedJWT jwt = new SignedJWT(new JWSHeader.Builder(JWSAlgorithm.RS256).type(JOSEObjectType.JWT).build(), claims);
        jwt.sign(new RSASSASigner((RSAPrivateKey) KEYS.getPrivate()));
        return "Bearer " + jwt.serialize();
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
    void theBffServiceTokenHasNoEngineRoleAndTheCallerIsTheCustomerInTheHeader() throws Exception {
        // ADR-0011 note 4: the plain BFF service token has no engine role, so the engine route refuses it.
        mvc.perform(get("/api/bpm/processes/v1/instances").header("Authorization", bffServiceToken())).andExpect(status().isForbidden());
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
    void aServiceTokenThatAsksForTheOptionalStartScopeCannotStartAPaymentForAnyoneInAHeader() throws Exception {
        mvc.perform(post("/process/v1/payments").header("Authorization", serviceTokenAskingForStartScope()).header("Idempotency-Key", "k-svc")
                        .header("X-Tenant-Id", "bank-a").header("X-Customer-Id", "C-1001")
                        .contentType(MediaType.APPLICATION_JSON).content(START_BODY))
                .andExpect(status().isForbidden()).andExpect(jsonPath("$.code").value("TOKEN_NOT_ALLOWED"));
        assertThat(refusals("NOT_A_CUSTOMER_TOKEN")).isGreaterThanOrEqualTo(1);
    }

    @Test
    void aHeaderNamingAnotherCustomerIsRefusedAndTheTokenIsNotMarkedUsed() throws Exception {
        String token = exchangedToken("jti-mismatch", 60, "svc:payment.start");
        mvc.perform(post("/process/v1/payments").header("Authorization", token).header("Idempotency-Key", "k-mm").header("X-Customer-Id", "C-1002")
                        .contentType(MediaType.APPLICATION_JSON).content(START_BODY))
                .andExpect(status().isForbidden()).andExpect(jsonPath("$.code").value("CALLER_MISMATCH"));
        assertThat(jdbc.sql("SELECT count(*) FROM prc_start_token_jti WHERE jti = 'jti-mismatch'").query(Integer.class).single()).isZero();
        assertThat(refusals("HEADER_DISAGREES_WITH_TOKEN")).isGreaterThanOrEqualTo(1);
    }

    @Test
    void anExpiredExchangedTokenIsRefused() throws Exception {
        mvc.perform(post("/process/v1/payments").header("Authorization", exchangedToken("jti-old", -120, "svc:payment.start"))
                .header("Idempotency-Key", "k-old").contentType(MediaType.APPLICATION_JSON).content(START_BODY)).andExpect(status().isUnauthorized());
    }

    @Test
    void aTokenLivedLongerThanTheCeilingIsRefused() throws Exception {
        mvc.perform(post("/process/v1/payments").header("Authorization", exchangedToken("jti-long", 900, "svc:payment.start"))
                .header("Idempotency-Key", "k-long").contentType(MediaType.APPLICATION_JSON).content(START_BODY))
                .andExpect(status().isUnauthorized()).andExpect(jsonPath("$.code").value("TOKEN_INVALID"));
    }

    @Test
    void theSameExchangedTokenCannotStartASecondPaymentWithANewIdempotencyKey() throws Exception {
        String token = exchangedToken("jti-replay", 60, "svc:payment.start");
        // The first call passes the token checks (the unknown payment type then answers 422, but the token is already used).
        mvc.perform(post("/process/v1/payments").header("Authorization", token).header("Idempotency-Key", "k-r1")
                .contentType(MediaType.APPLICATION_JSON).content("{}")).andExpect(status().isUnprocessableEntity());
        mvc.perform(post("/process/v1/payments").header("Authorization", token).header("Idempotency-Key", "k-r2")
                        .contentType(MediaType.APPLICATION_JSON).content(START_BODY))
                .andExpect(status().isUnauthorized()).andExpect(jsonPath("$.code").value("TOKEN_INVALID"));
        assertThat(refusals("TOKEN_REPLAYED")).isEqualTo(1);
    }

    @Test
    void anExchangedTokenCannotStartOrReadAnEngineProcessDirectly() throws Exception {
        String body = "{\"processKey\":\"pay-payment-v1\",\"variables\":{\"customerId\":\"C-9999\"}}";
        for (String path : List.of("/api/bpm/processes/v1/instances", "/api/bpm/rules/v1/rule-sets")) {
            mvc.perform(post(path).header("Authorization", exchangedToken("jti-eng-" + path.length(), 60, "svc:payment.start svc:payment.read svc:payment.step-up svc:payment.creditor.read svc:on-behalf"))
                    .contentType(MediaType.APPLICATION_JSON).content(body)).andExpect(status().isForbidden());
        }
        mvc.perform(get("/api/bpm/processes/v1/instances").header("Authorization", exchangedToken("jti-eng-get", 60, "svc:payment.start")))
                .andExpect(status().isForbidden());
        // Refused before the token is used: the engine route did not mark the jti.
        assertThat(jdbc.sql("SELECT count(*) FROM prc_start_token_jti WHERE jti LIKE 'jti-eng-%'").query(Integer.class).single()).isZero();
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
