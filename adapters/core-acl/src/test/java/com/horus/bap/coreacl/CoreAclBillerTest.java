package com.horus.bap.coreacl;

import static com.atlassian.oai.validator.mockmvc.OpenApiValidationMatchers.openApi;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import java.util.UUID;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.test.context.TestConfiguration;
import org.springframework.boot.webmvc.test.autoconfigure.AutoConfigureMockMvc;
import org.springframework.context.annotation.Bean;
import org.springframework.http.MediaType;
import org.springframework.security.oauth2.jwt.JwtDecoder;
import org.springframework.test.context.ActiveProfiles;
import org.springframework.test.context.DynamicPropertyRegistry;
import org.springframework.test.context.DynamicPropertySource;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.ResultActions;
import org.testcontainers.postgresql.PostgreSQLContainer;

/**
 * The biller directory and the card and loan figures of the simulated processor (D-087, D-114): the bank's own card and loan are
 * billers whose settlement the processor owns, and a figure the processor does not return is absent.
 */
@SpringBootTest(properties = {"acl.core.backend=simulated"})
@AutoConfigureMockMvc
@ActiveProfiles("simulator")
class CoreAclBillerTest {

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

    @Autowired MockMvc mvc;

    final String tenant = "bank-" + UUID.randomUUID().toString().substring(0, 8);

    ResultActions figures(String biller, String reference) throws Exception {
        return mvc.perform(post("/core/v1/billers/" + biller + ":read-figures").with(CoreAclTest.payments(tenant))
                .contentType(MediaType.APPLICATION_JSON).content("{\"reference\":\"" + reference + "\"}"))
                .andExpect(openApi().isValid(CoreAclTest.SPEC));
    }

    @Test
    void theOwnCardAndTheOwnLoanAreBillersWithTheProcessorsSettlementAccount() throws Exception {
        mvc.perform(get("/core/v1/billers").with(CoreAclTest.payments(tenant)))
                .andExpect(status().isOk()).andExpect(openApi().isValid(CoreAclTest.SPEC))
                .andExpect(jsonPath("$.data.length()").value(2))
                .andExpect(jsonPath("$.data[0].billerCode").value("OWN-CARD"))
                .andExpect(jsonPath("$.data[0].kind").value("OWN_CARD"))
                .andExpect(jsonPath("$.data[0].settlementAccountId").value("100-900001-0"))
                .andExpect(jsonPath("$.data[0].referenceCheck").value("LUHN"))
                .andExpect(jsonPath("$.data[1].billerCode").value("OWN-LOAN"))
                .andExpect(jsonPath("$.data[1].referenceCheck").doesNotExist());
    }

    @Test
    void aCardReturnsItsStatementBalanceMinimumDueAndDueDate() throws Exception {
        figures("OWN-CARD", "5555555555554444").andExpect(status().isOk())
                .andExpect(jsonPath("$.customerId").value("C-1001"))
                .andExpect(jsonPath("$.statementBalance.amountMinor").value(40000))
                .andExpect(jsonPath("$.minimumDue.amountMinor").value(2500))
                .andExpect(jsonPath("$.dueDate").value("2026-12-28"))
                .andExpect(jsonPath("$.instalment").doesNotExist());
    }

    @Test
    void aLoanReturnsItsInstalmentAndDueDateAndNoStatementBalanceOrMinimumDue() throws Exception {
        figures("OWN-LOAN", "LN00123456").andExpect(status().isOk())
                .andExpect(jsonPath("$.instalment.amountMinor").value(120000))
                .andExpect(jsonPath("$.dueDate").value("2026-12-31"))
                .andExpect(jsonPath("$.statementBalance").doesNotExist())
                .andExpect(jsonPath("$.minimumDue").doesNotExist());
    }

    @Test
    void anUnknownReferenceAndAnUnknownBillerAnswerTheSameSoTheCallFindsNoReference() throws Exception {
        String unknownReference = figures("OWN-CARD", "4000000000000002").andExpect(status().isNotFound())
                .andExpect(jsonPath("$.code").value("CORE_BILLER_REFERENCE_NOT_FOUND")).andReturn().getResponse().getContentAsString();
        String unknownBiller = figures("NO-SUCH", "5555555555554444").andExpect(status().isNotFound())
                .andExpect(jsonPath("$.code").value("CORE_BILLER_REFERENCE_NOT_FOUND")).andReturn().getResponse().getContentAsString();
        org.assertj.core.api.Assertions.assertThat(unknownBiller.replaceAll("\"(correlationId|instance)\":\"[^\"]*\"", ""))
                .isEqualTo(unknownReference.replaceAll("\"(correlationId|instance)\":\"[^\"]*\"", ""));
    }

    @Test
    void aBlankReferenceIsRefused() throws Exception {
        // Not checked against the contract: the contract itself forbids a blank reference.
        mvc.perform(post("/core/v1/billers/OWN-CARD:read-figures").with(CoreAclTest.payments(tenant))
                .contentType(MediaType.APPLICATION_JSON).content("{\"reference\":\" \"}"))
                .andExpect(status().isUnprocessableEntity()).andExpect(jsonPath("$.code").value("VALIDATION_FAILED"));
    }
}
