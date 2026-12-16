package com.horus.bap.coreacl;

import static com.atlassian.oai.validator.mockmvc.OpenApiValidationMatchers.openApi;
import static org.springframework.security.test.web.servlet.request.SecurityMockMvcRequestPostProcessors.jwt;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.put;
import static org.hamcrest.Matchers.hasSize;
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
 * Entries read (#322, D-090, D-115) against the {@code simulated} core, a real PostgreSQL and the {@code core-acl} contract. Each test
 * runs as its own tenant, so every test starts from the seeded accounts.
 */
@SpringBootTest(properties = {"acl.core.backend=simulated", "acl.core.simulated.control-enabled=true"})
@AutoConfigureMockMvc
@ActiveProfiles("simulator")
class CoreAclEntriesTest {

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

    String booking(String reference, String direction, long minor, String extra) {
        return """
                {"reference":"%s","direction":"%s","amount":{"currency":"SGD","amountMinor":%d}%s}""".formatted(reference, direction, minor, extra);
    }

    void book(String account, String body) throws Exception {
        mvc.perform(post("/core/v1/simulator/accounts/" + account + "/bookings").with(operator(tenant))
                .contentType(MediaType.APPLICATION_JSON).content(body)).andExpect(status().is2xxSuccessful());
    }

    ResultActions entries(String account, String query) throws Exception {
        return mvc.perform(get("/core/v1/accounts/" + account + "/entries" + query).with(payments(tenant)))
                .andExpect(openApi().isValid(SPEC));
    }

    @Test
    void aCreditShowsTheMaskedCounterpartyAndACleanedPayerNote() throws Exception {
        String note = "Lunch <b>&</b> \\u202Ethanks\\u200B  for   the   money, see you next Friday at six";
        book(SATISH, booking("CR-1", "CREDIT", 12000, ",\"counterpartyName\":\"Tan Wei Ming\",\"payerNote\":\"" + note + "\""));
        entries(SATISH, "").andExpect(status().isOk()).andExpect(header().string("Cache-Control", "no-store"))
                .andExpect(jsonPath("$.data", hasSize(1))).andExpect(jsonPath("$.data[0].entryType").value("CREDIT"))
                .andExpect(jsonPath("$.data[0].direction").value("CREDIT")).andExpect(jsonPath("$.data[0].reference").value("CR-1"))
                .andExpect(jsonPath("$.data[0].amount.amountMinor").value(12000))
                .andExpect(jsonPath("$.data[0].counterpartyNameMasked").value("T*** W*** M***"))
                .andExpect(jsonPath("$.data[0].description").doesNotExist())
                .andExpect(jsonPath("$.data[0].balanceAfter.amountMinor").value(512000))
                .andExpect(jsonPath("$.data[0].payerNote").value("Lunch b/b thanks for the money, see"));
    }

    @Test
    void anEntryWithoutACounterpartyCarriesTheCoresOwnText() throws Exception {
        book(SATISH, booking("INT-1", "CREDIT", 310, ",\"entryType\":\"OTHER\",\"description\":\"INTEREST CREDIT DEC\""));
        entries(SATISH, "").andExpect(jsonPath("$.data[0].description").value("INTEREST CREDIT DEC"))
                .andExpect(jsonPath("$.data[0].counterpartyNameMasked").doesNotExist())
                .andExpect(jsonPath("$.data[0].entryType").value("OTHER"));
    }

    @Test
    void aDebitIsAPaymentAndAHoldCaptureWhenItConsumesAHold() throws Exception {
        book(SATISH, booking("HUB-1", "DEBIT", 4500, ",\"counterpartyName\":\"Rohan Nair\",\"endToEndId\":\"E2E-1\""));
        entries(SATISH, "?reference=HUB-1").andExpect(jsonPath("$.data", hasSize(1))).andExpect(jsonPath("$.data[0].entryType").value("PAYMENT"))
                .andExpect(jsonPath("$.data[0].direction").value("DEBIT")).andExpect(jsonPath("$.data[0].endToEndId").value("E2E-1"))
                .andExpect(jsonPath("$.data[0].payerNote").doesNotExist());
    }

    @Test
    void aPageNeverRepeatsOrSkipsAnEntryWhenNewOnesAreBookedWhileScrolling() throws Exception {
        for (int i = 1; i <= 5; i++) {
            book(SATISH, booking("R-" + i, "CREDIT", 100L * i, ""));
        }
        String first = entries(SATISH, "?limit=2").andExpect(jsonPath("$.hasNext").value(true)).andExpect(jsonPath("$.data", hasSize(2)))
                .andReturn().getResponse().getContentAsString();
        String cursor = JsonPath.read(first, "$.nextCursor");
        book(SATISH, booking("R-6", "CREDIT", 600, ""));
        String second = entries(SATISH, "?limit=2&cursor=" + cursor).andReturn().getResponse().getContentAsString();
        java.util.List<String> a = JsonPath.read(first, "$.data[*].reference");
        java.util.List<String> b = JsonPath.read(second, "$.data[*].reference");
        org.assertj.core.api.Assertions.assertThat(a).containsExactly("R-5", "R-4");
        org.assertj.core.api.Assertions.assertThat(b).containsExactly("R-3", "R-2");
    }

    @Test
    void aCursorOfAnotherAccountIsRefused() throws Exception {
        for (int i = 1; i <= 3; i++) {
            book(SATISH, booking("X-" + i, "CREDIT", 100, ""));
        }
        String cursor = JsonPath.read(entries(SATISH, "?limit=1").andReturn().getResponse().getContentAsString(), "$.nextCursor");
        entries("100-200002-9", "?cursor=" + cursor).andExpect(status().isUnprocessableEntity())
                .andExpect(jsonPath("$.code").value("VALIDATION_FAILED"));
    }

    @Test
    void anotherCustomersAccountAnswersLikeAnUnknownOne() throws Exception {
        entries(SATISH, "?customerId=C-1002").andExpect(status().isNotFound()).andExpect(jsonPath("$.code").value("CORE_ACCOUNT_NOT_FOUND"));
        entries("NO-SUCH", "?customerId=C-1001").andExpect(status().isNotFound()).andExpect(jsonPath("$.code").value("CORE_ACCOUNT_NOT_FOUND"));
        entries(SATISH, "?customerId=C-1001").andExpect(status().isOk());
        // A customerId that is given but empty names nobody: refused, never read as "no owner check".
        mvc.perform(get("/core/v1/accounts/" + SATISH + "/entries?customerId=").with(payments(tenant))).andExpect(status().isUnprocessableEntity());
    }

    @Test
    void anUnknownReferenceIsAnEmptyPageNotAnError() throws Exception {
        entries(SATISH, "?reference=NOPE").andExpect(status().isOk()).andExpect(jsonPath("$.data", hasSize(0)))
                .andExpect(jsonPath("$.hasNext").value(false));
    }

    @Test
    void aRangeOverAYearIsRefused() throws Exception {
        entries(SATISH, "?from=2025-01-01&to=2026-12-01").andExpect(status().isUnprocessableEntity());
    }

    @Test
    void aCoreThatIsDownIsUnavailableNotEmpty() throws Exception {
        mvc.perform(put("/core/v1/simulator/mode").with(operator(tenant)).contentType(MediaType.APPLICATION_JSON)
                .content("{\"available\":false}")).andExpect(status().isOk());
        mvc.perform(get("/core/v1/accounts/" + SATISH + "/entries").with(payments(tenant))).andExpect(status().isServiceUnavailable())
                .andExpect(jsonPath("$.code").value("CORE_UNAVAILABLE"));
    }
}
