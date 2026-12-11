package com.horus.bap.iam.contracts;

import static org.springframework.security.test.web.servlet.request.SecurityMockMvcRequestPostProcessors.jwt;
import static org.springframework.security.test.web.servlet.setup.SecurityMockMvcConfigurers.springSecurity;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;

import io.restassured.module.mockmvc.RestAssuredMockMvc;
import com.horus.bap.iam.adapter.out.crypto.HmacStepUpHasher;
import com.horus.bap.iam.config.SimulatorGuard;
import com.horus.bap.iam.domain.model.StepUpBinding;
import java.util.Map;
import org.junit.jupiter.api.BeforeEach;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.test.context.TestConfiguration;
import org.springframework.context.annotation.Bean;
import org.springframework.security.core.authority.SimpleGrantedAuthority;
import org.springframework.security.oauth2.jwt.JwtDecoder;
import org.springframework.test.context.ActiveProfiles;
import org.springframework.test.context.DynamicPropertyRegistry;
import org.springframework.test.context.DynamicPropertySource;
import org.springframework.test.web.servlet.setup.MockMvcBuilders;
import org.springframework.web.context.WebApplicationContext;
import org.testcontainers.postgresql.PostgreSQLContainer;

/** Producer contract base for the edges payment-process to iam (W75) and acting service to iam step-up (#372). Runs on a real PostgreSQL with seeded devices. */
@SpringBootTest(properties = {
        "horus.events.relay-enabled=false",
        "spring.kafka.admin.fail-fast=false",
        "spring.kafka.admin.auto-create=false",
        "horus.iam.step-up.binding-key=" + ContractBase.BINDING_KEY
})
@ActiveProfiles(SimulatorGuard.PROFILE)
public abstract class ContractBase {

    static final String BINDING_KEY = "test-binding-key-test-binding-key-0001";

    static final PostgreSQLContainer POSTGRES = new PostgreSQLContainer("postgres:17-alpine");

    static {
        POSTGRES.start();
    }

    @DynamicPropertySource
    static void props(DynamicPropertyRegistry r) {
        r.add("spring.datasource.url", () -> POSTGRES.getJdbcUrl() + "&currentSchema=iam");
        r.add("spring.datasource.username", POSTGRES::getUsername);
        r.add("spring.datasource.password", POSTGRES::getPassword);
        r.add("spring.flyway.locations", () -> "classpath:db/migration,classpath:db/seed");
    }

    @TestConfiguration
    static class StubJwt {
        @Bean
        JwtDecoder jwtDecoder() {
            return token -> {
                throw new IllegalStateException("contract tests use the jwt() post processor");
            };
        }
    }

    @Autowired WebApplicationContext context;
    @Autowired JdbcClient jdbc;

    static final String CHALLENGE = "sup_01JZ00000000000000000000C1";
    static final String TOKEN = "sut_contractcontractcontractcontractcontract0";

    /** A verified, unused step-up of Satish for adding Rohan's DBS account, reset before every contract test. */
    void seedVerifiedStepUp() {
        String bindingHash = new HmacStepUpHasher(BINDING_KEY).hash(
                new StepUpBinding("PAYEE_ADD", Map.of("payeeType", "ACCOUNT", "payeeRef", "DBSSSGSG:0123456789")).canonical(CHALLENGE));
        jdbc.sql("DELETE FROM iam_step_up_challenge WHERE tenant_id = 'bank-a' AND challenge_id = ?").param(CHALLENGE).update();
        jdbc.sql("""
                INSERT INTO iam_step_up_challenge (tenant_id, challenge_id, party_id, action, method, binding_hash, status, attempts,
                    max_attempts, created_at, expires_at, verified_at, token_hash, token_expires_at)
                VALUES ('bank-a', ?, 'C-1001', 'PAYEE_ADD', 'PASSKEY', ?, 'VERIFIED', 0, 5, now(), now() + interval '3 minutes', now(),
                    ?, now() + interval '1 day')
                """).params(CHALLENGE, bindingHash, StepUpBinding.sha256(TOKEN)).update();
    }

    static final String SIGN_CHALLENGE = "sup_01JZ00000000000000000000S2";
    static final String SIGN_TOKEN = "sut_paymentssignpaymentssignpaymentssignpayment";
    static final String SIGN_EXPIRED_CHALLENGE = "sup_01JZ00000000000000000000S3";
    static final String SIGN_EXPIRED_TOKEN = "sut_paymentsexpiredpaymentsexpiredpaymentsexpir";

    /**
     * For payments signing an order (#381): Satish's verified step-up for S$1,000.00 from his savings account to Rohan's account
     * (order pmt_01JD00000000000000000000S1), and one for order pmt_01JD00000000000000000000S3 whose token has expired.
     */
    void seedOrderSignStepUps() {
        seedSign(SIGN_CHALLENGE, SIGN_TOKEN, "pmt_01JD00000000000000000000S1", "now() + interval '2 minutes'");
        seedSign(SIGN_EXPIRED_CHALLENGE, SIGN_EXPIRED_TOKEN, "pmt_01JD00000000000000000000S3", "now() - interval '1 minute'");
    }

    private void seedSign(String challenge, String token, String paymentId, String tokenExpiresAt) {
        Map<String, String> facts = Map.of("paymentId", paymentId, "debtorAccountId", "100-200001-1", "creditorRef", "100-300001-1",
                "currency", "SGD", "amountMinor", "100000");
        String bindingHash = new HmacStepUpHasher(BINDING_KEY).hash(new StepUpBinding("PAYMENT_ORDER_SIGN", facts).canonical(challenge));
        jdbc.sql("DELETE FROM iam_step_up_challenge WHERE tenant_id = 'bank-a' AND challenge_id = ?").param(challenge).update();
        jdbc.sql("""
                INSERT INTO iam_step_up_challenge (tenant_id, challenge_id, party_id, action, method, binding_hash, status, attempts,
                    max_attempts, created_at, expires_at, verified_at, token_hash, token_expires_at)
                VALUES ('bank-a', ?, 'C-1001', 'PAYMENT_ORDER_SIGN', 'PASSKEY', ?, 'VERIFIED', 0, 5, now(), now() + interval '3 minutes',
                    now(), ?, %s)
                """.formatted(tokenExpiresAt)).params(challenge, bindingHash, StepUpBinding.sha256(token)).update();
    }

    @BeforeEach
    void givenState() {
        seedVerifiedStepUp();
        seedOrderSignStepUps();
        var service = jwt().jwt(j -> j.claim("tenant_id", "bank-a"))
                .authorities(new SimpleGrantedAuthority("SCOPE_svc:iam.read"), new SimpleGrantedAuthority("SCOPE_svc:iam.step-up.consume"),
                        new SimpleGrantedAuthority("SCOPE_svc:on-behalf"));
        var mvc = MockMvcBuilders.webAppContextSetup(context).apply(springSecurity())
                .defaultRequest(get("/").with(service)).build();
        RestAssuredMockMvc.mockMvc(mvc);
    }
}
