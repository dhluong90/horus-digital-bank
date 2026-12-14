package com.horus.bap.coreacl;

import static com.atlassian.oai.validator.mockmvc.OpenApiValidationMatchers.openApi;
import static org.springframework.security.test.web.servlet.request.SecurityMockMvcRequestPostProcessors.jwt;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.put;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.header;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import com.horus.bap.commons.money.Money;
import com.horus.bap.coreacl.application.port.out.CoreBackend;
import com.horus.bap.coreacl.domain.model.PlaceHold;
import com.jayway.jsonpath.JsonPath;
import java.time.Instant;
import java.util.UUID;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.test.context.TestConfiguration;
import org.springframework.boot.webmvc.test.autoconfigure.AutoConfigureMockMvc;
import org.springframework.context.annotation.Bean;
import org.springframework.http.MediaType;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.security.core.authority.SimpleGrantedAuthority;
import org.springframework.security.oauth2.jwt.JwtDecoder;
import org.springframework.test.context.ActiveProfiles;
import org.springframework.test.context.DynamicPropertyRegistry;
import org.springframework.test.context.DynamicPropertySource;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.ResultActions;
import org.springframework.test.web.servlet.request.RequestPostProcessor;
import org.testcontainers.postgresql.PostgreSQLContainer;

/**
 * Money Lock liens against the {@code simulated} core, a real PostgreSQL and the {@code core-acl} contract. Each test
 * runs as its own tenant, so every test starts from the seeded accounts.
 */
@SpringBootTest(properties = {"acl.core.backend=simulated", "acl.core.simulated.control-enabled=true"})
@AutoConfigureMockMvc
@ActiveProfiles("simulator")
class CoreAclLienTest {

    static final PostgreSQLContainer POSTGRES = new PostgreSQLContainer("postgres:17-alpine");

    static {
        POSTGRES.start();
    }

    @DynamicPropertySource
    static void props(DynamicPropertyRegistry r) {
        r.add("spring.datasource.url", () -> POSTGRES.getJdbcUrl() + "&currentSchema=core_acl");
        r.add("spring.datasource.username", POSTGRES::getUsername);
        r.add("spring.datasource.password", POSTGRES::getPassword);
    }

    @TestConfiguration
    static class Security {
        @Bean
        JwtDecoder jwtDecoder() {
            return token -> {
                throw new IllegalStateException("tests use the jwt() post processor");
            };
        }
    }

    static final String SPEC = "../../libs/adapter-sdk/api/core-acl.yaml";
    static final String SATISH = "100-200001-1";   // SGD 5,000.00
    static final String ROHAN = "100-300001-5";    // SGD 300.00
    static final String RESTRICTED = "100-300004-9";

    @Autowired MockMvc mvc;

    String tenant;

    @BeforeEach
    void freshBank() {
        tenant = "bank-" + UUID.randomUUID().toString().substring(0, 8);
    }

    static RequestPostProcessor payments(String tenant) {
        return jwt().jwt(j -> j.claim("tenant_id", tenant)).authorities(new SimpleGrantedAuthority("SCOPE_svc:core-acl.write"),
                new SimpleGrantedAuthority("SCOPE_svc:core-acl.read"));
    }

    static RequestPostProcessor operator(String tenant) {
        return jwt().jwt(j -> j.claim("tenant_id", tenant)).authorities(new SimpleGrantedAuthority("SCOPE_svc:core-acl.simulate"));
    }

    static String lien(String account, long minor, String reference) {
        return """
                {"accountId":"%s","amount":{"currency":"SGD","amountMinor":%d},"reference":"%s","reason":"MONEY_LOCK",
                 "releaseRestriction":"STEP_UP"}""".formatted(account, minor, reference);
    }

    ResultActions place(String key, String body) throws Exception {
        return mvc.perform(post("/core/v1/liens").with(payments(tenant)).header("Idempotency-Key", key)
                .contentType(MediaType.APPLICATION_JSON).content(body)).andExpect(openApi().isValid(SPEC));
    }

    ResultActions release(String key, String lienId, String restriction) throws Exception {
        return mvc.perform(post("/core/v1/liens/" + lienId + ":release").with(payments(tenant)).header("Idempotency-Key", key)
                .contentType(MediaType.APPLICATION_JSON).content("{\"satisfiedRestriction\":\"" + restriction + "\"}"))
                .andExpect(openApi().isValid(SPEC));
    }

    ResultActions account(String id) throws Exception {
        return mvc.perform(get("/core/v1/accounts/" + id).with(payments(tenant))).andExpect(status().isOk())
                .andExpect(openApi().isValid(SPEC));
    }

    ResultActions debit(String reference, long minor) throws Exception {
        return mvc.perform(post("/core/v1/simulator/accounts/" + SATISH + "/bookings").with(operator(tenant))
                .contentType(MediaType.APPLICATION_JSON)
                .content("{\"reference\":\"" + reference + "\",\"direction\":\"DEBIT\",\"amount\":{\"currency\":\"SGD\",\"amountMinor\":" + minor + "}}"));
    }

    static String lienId(ResultActions r) throws Exception {
        return JsonPath.read(r.andReturn().getResponse().getContentAsString(), "$.lienId");
    }

    @Test
    void aLienLowersAvailableBalanceIsListedApartFromHoldsAndAReplayReturnsTheSameLien() throws Exception {
        String key = "lck_1:lien:place:1";
        String id = lienId(place(key, lien(SATISH, 100000, "lck_1")).andExpect(status().isCreated())
                .andExpect(jsonPath("$.status").value("ACTIVE")).andExpect(jsonPath("$.releaseRestriction").value("STEP_UP"))
                .andExpect(jsonPath("$.requestKey").value(key)));
        place(key, lien(SATISH, 100000, "lck_1")).andExpect(status().isOk())
                .andExpect(header().string("Idempotency-Replayed", "true")).andExpect(jsonPath("$.lienId").value(id));
        place(key, lien(SATISH, 200000, "lck_1")).andExpect(status().isUnprocessableEntity())
                .andExpect(jsonPath("$.code").value("IDEMPOTENCY_KEY_REUSE_MISMATCH"));
        account(SATISH).andExpect(jsonPath("$.balance.amountMinor").value(500000))
                .andExpect(jsonPath("$.availableBalance.amountMinor").value(400000))
                .andExpect(jsonPath("$.restrictions[0]").value("LIEN_PRESENT"))
                .andExpect(jsonPath("$.liens.length()").value(1)).andExpect(jsonPath("$.liens[0].lienId").value(id));
        mvc.perform(get("/core/v1/liens").param("accountId", SATISH).with(payments(tenant))).andExpect(status().isOk())
                .andExpect(openApi().isValid(SPEC)).andExpect(jsonPath("$.data.length()").value(1));
        mvc.perform(get("/core/v1/liens").param("reference", "lck_1").with(payments(tenant))).andExpect(status().isOk())
                .andExpect(openApi().isValid(SPEC)).andExpect(jsonPath("$.data[0].lienId").value(id));
        mvc.perform(get("/core/v1/holds").param("reference", "lck_1").with(payments(tenant)))
                .andExpect(jsonPath("$.data.length()").value(0));
    }

    @Test
    void aLienOverTheAvailableBalanceIsRefusedAndPlacesNothing() throws Exception {
        place("k-over", lien(ROHAN, 50000, "lck_2")).andExpect(status().isUnprocessableEntity())
                .andExpect(jsonPath("$.code").value("CORE_INSUFFICIENT_FUNDS"));
        place("k-over", lien(ROHAN, 50000, "lck_2")).andExpect(status().isUnprocessableEntity())
                .andExpect(jsonPath("$.code").value("CORE_INSUFFICIENT_FUNDS"));
        place("k-zero", lien(ROHAN, 0, "lck_2")).andExpect(status().isUnprocessableEntity())
                .andExpect(jsonPath("$.code").value("VALIDATION_FAILED"));
        account(ROHAN).andExpect(jsonPath("$.availableBalance.amountMinor").value(30000)).andExpect(jsonPath("$.liens.length()").value(0));
    }

    @Test
    void theCoreRefusesADebitFromLockedFundsUntilTheLienIsReleased() throws Exception {
        String id = lienId(place("k-lock", lien(SATISH, 400000, "lck_3")).andExpect(status().isCreated()));
        debit("hub-1", 150000).andExpect(status().isUnprocessableEntity()).andExpect(jsonPath("$.code").value("CORE_FUNDS_LOCKED"));
        debit("hub-2", 100000).andExpect(status().isCreated()); // SGD 1,000 of the unlocked SGD 1,000 is still free
        account(SATISH).andExpect(jsonPath("$.balance.amountMinor").value(400000))
                .andExpect(jsonPath("$.availableBalance.amountMinor").value(0));
        debit("hub-3", 1).andExpect(status().isUnprocessableEntity()).andExpect(jsonPath("$.code").value("CORE_FUNDS_LOCKED"));
        release("k-unlock", id, "STEP_UP").andExpect(status().isOk());
        debit("hub-3", 150000).andExpect(status().isCreated());
    }

    @Test
    void aLienIsReleasedOnlyUnderItsRestrictionAndAReleaseIsIdempotent() throws Exception {
        String id = lienId(place("k-r", lien(SATISH, 100000, "lck_4")).andExpect(status().isCreated()));
        release("k-wrong", id, "BRANCH").andExpect(status().isUnprocessableEntity())
                .andExpect(jsonPath("$.code").value("CORE_LIEN_RESTRICTION_NOT_MET"));
        account(SATISH).andExpect(jsonPath("$.availableBalance.amountMinor").value(400000));
        release("k-ok", id, "STEP_UP").andExpect(status().isOk()).andExpect(jsonPath("$.status").value("RELEASED"))
                .andExpect(jsonPath("$.releasedAt").exists());
        release("k-ok", id, "STEP_UP").andExpect(status().isOk()).andExpect(header().string("Idempotency-Replayed", "true"));
        release("k-again", id, "STEP_UP").andExpect(status().isOk()).andExpect(jsonPath("$.status").value("RELEASED"));
        release("k-none", "LIN-999999", "STEP_UP").andExpect(status().isNotFound())
                .andExpect(jsonPath("$.code").value("CORE_LIEN_NOT_FOUND"));
        account(SATISH).andExpect(jsonPath("$.availableBalance.amountMinor").value(500000))
                .andExpect(jsonPath("$.liens.length()").value(0));
    }

    @Test
    void anExpiredLienNoLongerLocksFundsAndCannotBeReleased() throws Exception {
        String body = """
                {"accountId":"%s","amount":{"currency":"SGD","amountMinor":100000},"reference":"lck_5","reason":"MONEY_LOCK",
                 "releaseRestriction":"STEP_UP","expiresAt":"%s"}""".formatted(SATISH, Instant.now().plusSeconds(1));
        String id = lienId(place("k-exp", body).andExpect(status().isCreated()));
        Thread.sleep(1500);
        account(SATISH).andExpect(jsonPath("$.availableBalance.amountMinor").value(500000));
        release("k-exp-r", id, "STEP_UP").andExpect(status().isConflict()).andExpect(jsonPath("$.code").value("CORE_LIEN_STATE_CONFLICT"));
    }

    @Test
    void aPastExpiryIsRefusedOnPlaceAndPlacesNothing() throws Exception {
        String body = """
                {"accountId":"%s","amount":{"currency":"SGD","amountMinor":100000},"reference":"lck_6","reason":"MONEY_LOCK",
                 "releaseRestriction":"STEP_UP","expiresAt":"2020-01-01T00:00:00Z"}""".formatted(SATISH);
        place("k-past", body).andExpect(status().isUnprocessableEntity()).andExpect(jsonPath("$.code").value("VALIDATION_FAILED"));
        account(SATISH).andExpect(jsonPath("$.availableBalance.amountMinor").value(500000)).andExpect(jsonPath("$.liens.length()").value(0));
    }

    @Test
    void reusingAReleaseKeyWithAnotherBodyIsRejected() throws Exception {
        String id = lienId(place("k-rk", lien(SATISH, 100000, "lck_7")).andExpect(status().isCreated()));
        release("k-rel", id, "STEP_UP").andExpect(status().isOk());
        release("k-rel", id, "BRANCH").andExpect(status().isUnprocessableEntity())
                .andExpect(jsonPath("$.code").value("IDEMPOTENCY_KEY_REUSE_MISMATCH"));
    }

    @Test
    void anotherTenantCannotSeeOrReleaseALien() throws Exception {
        String id = lienId(place("k-t", lien(SATISH, 100000, "lck_8")).andExpect(status().isCreated()));
        String other = "bank-other-" + UUID.randomUUID().toString().substring(0, 8);
        mvc.perform(post("/core/v1/liens/" + id + ":release").with(payments(other)).header("Idempotency-Key", "k-x")
                .contentType(MediaType.APPLICATION_JSON).content("{\"satisfiedRestriction\":\"STEP_UP\"}"))
                .andExpect(status().isNotFound()).andExpect(jsonPath("$.code").value("CORE_LIEN_NOT_FOUND"));
        mvc.perform(get("/core/v1/liens").param("reference", "lck_8").with(payments(other))).andExpect(status().isOk())
                .andExpect(jsonPath("$.data.length()").value(0));
        account(SATISH).andExpect(jsonPath("$.availableBalance.amountMinor").value(400000));
    }
}
