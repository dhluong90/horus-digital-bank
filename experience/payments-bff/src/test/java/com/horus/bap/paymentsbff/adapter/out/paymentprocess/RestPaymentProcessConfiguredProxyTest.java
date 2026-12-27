package com.horus.bap.paymentsbff.adapter.out.paymentprocess;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.springframework.test.web.client.match.MockRestRequestMatchers.jsonPath;
import static org.springframework.test.web.client.match.MockRestRequestMatchers.requestTo;
import static org.springframework.test.web.client.response.MockRestResponseCreators.withStatus;
import static org.springframework.test.web.client.response.MockRestResponseCreators.withSuccess;

import com.horus.bap.commons.money.Money;
import com.horus.bap.paymentsbff.application.port.out.PaymentProcess.Start;
import com.horus.bap.paymentsbff.config.MethodsProperties;
import java.util.Map;
import java.util.Set;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.http.HttpStatus;
import org.springframework.http.MediaType;
import org.springframework.test.web.client.MockRestServiceServer;
import org.springframework.web.client.RestClient;
import tools.jackson.databind.json.JsonMapper;

/**
 * #340: a PayNow type added by configuration (channel type FAMILY_ALLOWANCE, profile type SG_FAMILY_ALLOWANCE) is started under its
 * profile type, with the lookup of the name check and no account, and reads back as a proxy payment.
 */
class RestPaymentProcessConfiguredProxyTest {

    static final String PMT = "pmt_01JD00000000000000000000F1";
    MockRestServiceServer server;
    RestPaymentProcess adapter;

    @BeforeEach
    void signedIn() {
        var builder = RestClient.builder().baseUrl("http://process");
        server = MockRestServiceServer.bindTo(builder).build();
        adapter = new RestPaymentProcess(builder.build(), JsonMapper.builder().build(),
                new com.horus.bap.commons.web.ServiceTokenProvider(null, "payments-bff-svc", null, RestClient.builder(), java.time.Clock.systemUTC()),
                new com.horus.bap.paymentsbff.application.port.out.TokenExchange() {
                    @Override
                    public String exchange(String customerToken) {
                        return "exchanged";
                    }

                    @Override
                    public String exchange(String customerToken, String scope) {
                        return "exchanged";
                    }
                }, 2, Map.of("customer-pwa", "WEB"), "svc:payment.duplicate-answer tenant", "svc:payment.read tenant",
                Map.of("FAMILY_ALLOWANCE", "SG_FAMILY_ALLOWANCE"));
        var jwt = org.springframework.security.oauth2.jwt.Jwt.withTokenValue("satish").header("alg", "none").claim("sub", "u").claim("azp", "customer-pwa").build();
        org.springframework.security.core.context.SecurityContextHolder.getContext().setAuthentication(
                new org.springframework.security.oauth2.server.resource.authentication.JwtAuthenticationToken(jwt));
    }

    @AfterEach
    void signOut() {
        org.springframework.security.core.context.SecurityContextHolder.clearContext();
    }

    @Test
    void aConfiguredPayNowTypeStartsUnderItsProfileTypeWithTheLookupAndNoAccount() {
        server.expect(requestTo("http://process/process/v1/payments"))
                .andExpect(jsonPath("$.paymentType").value("SG_FAMILY_ALLOWANCE"))
                .andExpect(jsonPath("$.proxyLookupId").value("pxl_1"))
                .andExpect(jsonPath("$.creditorAccount").doesNotExist())
                .andExpect(jsonPath("$.creditorAccountId").doesNotExist())
                .andRespond(withStatus(HttpStatus.ACCEPTED).contentType(MediaType.APPLICATION_JSON)
                        .body("{\"paymentId\":\"" + PMT + "\",\"status\":\"PENDING\"}"));
        var started = adapter.start("bank-a", "C-1001", "k-fa", new Start("FAMILY_ALLOWANCE", "100-200001-1", null, null,
                Money.ofMinor("SGD", 30000), "May allowance", null, "pxl_1", null, null, null));
        assertThat(started.paymentId()).isEqualTo(PMT);
        server.verify();
    }

    @Test
    void thePayNowProxyTypeStillStartsAsSgP2p() {
        server.expect(requestTo("http://process/process/v1/payments")).andExpect(jsonPath("$.paymentType").value("SG_P2P"))
                .andRespond(withStatus(HttpStatus.ACCEPTED).contentType(MediaType.APPLICATION_JSON)
                        .body("{\"paymentId\":\"" + PMT + "\",\"status\":\"PENDING\"}"));
        adapter.start("bank-a", "C-1001", "k-p", new Start("PAYNOW_PROXY", "100-200001-1", null, null, Money.ofMinor("SGD", 2500), null, null,
                "pxl_1", null, null, null));
        server.verify();
    }

    @Test
    void aTypeThatIsNotConfiguredIsRefusedBeforeAnyCall() {
        assertThatThrownBy(() -> adapter.start("bank-a", "C-1001", "k-x", new Start("FAMILY_BONUS", "100-200001-1", "x", null,
                Money.ofMinor("SGD", 100), null, null, null, null, null, null)))
                .hasMessageContaining("not supported");
        server.verify();
    }

    @Test
    void aConfiguredPayNowCaseReadsBackAsAProxyPayment() {
        server.expect(requestTo("http://process/process/v1/payments/" + PMT)).andRespond(withSuccess("""
                {"paymentId":"%s","status":"COMPLETED","paymentType":"SG_FAMILY_ALLOWANCE","debtorAccountId":"100-200001-1",
                 "instructedAmount":{"currency":"SGD","amountMinor":30000},"createdAt":"2026-12-10T09:00:00Z"}""".formatted(PMT),
                MediaType.APPLICATION_JSON));
        var status = adapter.find("bank-a", "C-1001", PMT).orElseThrow();
        assertThat(status.type()).isEqualTo("PAYNOW_PROXY");
        // AT-22: the configured channel type the customer chose is read back beside it, from configuration only.
        assertThat(status.channelType()).isEqualTo("FAMILY_ALLOWANCE");
    }

    @Test
    void aBuiltInProxyCaseCarriesNoChannelType() {
        server.expect(requestTo("http://process/process/v1/payments/" + PMT)).andRespond(withSuccess("""
                {"paymentId":"%s","status":"COMPLETED","paymentType":"SG_P2P","debtorAccountId":"100-200001-1",
                 "instructedAmount":{"currency":"SGD","amountMinor":2500},"createdAt":"2026-12-10T09:00:00Z"}""".formatted(PMT),
                MediaType.APPLICATION_JSON));
        assertThat(adapter.find("bank-a", "C-1001", PMT).orElseThrow().channelType()).isNull();
    }

    @Test
    void aProxyTypeMustBeAChannelTypeAndNotBuiltIn() {
        var channels = Map.of("FAMILY_ALLOWANCE", "SG_FAMILY_ALLOWANCE", "PAYNOW_PROXY", "SG_P2P");
        assertThat(new MethodsProperties(channels, Set.of("FAMILY_ALLOWANCE"), Map.of("FAMILY_ALLOWANCE", "Family allowance"),
                Map.of("FAMILY_ALLOWANCE", java.util.List.of("PAYNOW_MOBILE")), false).proxyPaymentTypes())
                .containsExactly(Map.entry("FAMILY_ALLOWANCE", "SG_FAMILY_ALLOWANCE"));
        assertThatThrownBy(() -> new MethodsProperties(channels, Set.of("TYPO"), Map.of(), Map.of(), false)).hasMessageContaining("not a channel type");
        assertThatThrownBy(() -> new MethodsProperties(channels, Set.of("PAYNOW_PROXY"), Map.of(), Map.of(), false)).hasMessageContaining("built-in");
    }
}
