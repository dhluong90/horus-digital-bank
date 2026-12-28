package com.horus.bap.paymentsbff.adapter.out.paymentprocess;

import static org.assertj.core.api.Assertions.assertThat;
import static org.springframework.test.web.client.match.MockRestRequestMatchers.content;
import static org.springframework.test.web.client.match.MockRestRequestMatchers.header;
import static org.springframework.test.web.client.match.MockRestRequestMatchers.jsonPath;
import static org.springframework.test.web.client.match.MockRestRequestMatchers.method;
import static org.springframework.test.web.client.match.MockRestRequestMatchers.requestTo;
import static org.springframework.test.web.client.response.MockRestResponseCreators.withStatus;
import static org.springframework.test.web.client.response.MockRestResponseCreators.withSuccess;

import com.horus.bap.commons.money.Money;
import com.horus.bap.paymentsbff.application.port.out.PaymentProcess.Creditor;
import com.horus.bap.paymentsbff.application.port.out.PaymentProcess.Overseas;
import com.horus.bap.paymentsbff.application.port.out.PaymentProcess.Start;
import com.horus.bap.paymentsbff.domain.model.PaymentStatus.State;
import java.util.Map;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.http.HttpMethod;
import org.springframework.http.HttpStatus;
import org.springframework.http.MediaType;
import org.springframework.test.web.client.MockRestServiceServer;
import org.springframework.web.client.RestClient;
import tools.jackson.databind.json.JsonMapper;

/** The exact calls to payment-process for a payment abroad (M6, #338), against a recording server: the body sent, and what the reads give back. */
class RestPaymentProcessOverseasTest {

    static final String PMT = "pmt_01JD00000000000000000000D1";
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
                }, 2, Map.of("customer-pwa", "WEB"), "svc:payment.duplicate-answer tenant");
        var jwt = org.springframework.security.oauth2.jwt.Jwt.withTokenValue("satish").header("alg", "none").claim("sub", "u").claim("azp", "customer-pwa").build();
        org.springframework.security.core.context.SecurityContextHolder.getContext().setAuthentication(
                new org.springframework.security.oauth2.server.resource.authentication.JwtAuthenticationToken(jwt));
    }

    @AfterEach
    void signOut() {
        org.springframework.security.core.context.SecurityContextHolder.clearContext();
    }

    @Test
    void theOrderIsSentAsTypedWithOverseasKindNoAccountIdAndTheCallersKey() {
        server.expect(requestTo("http://process/process/v1/payments")).andExpect(method(HttpMethod.POST)).andExpect(header("Idempotency-Key", "k-1"))
                .andExpect(header("Authorization", "Bearer exchanged"))
                .andExpect(jsonPath("$.paymentType").value("SG_SWIFT_OUT"))
                .andExpect(jsonPath("$.creditorAccountId").doesNotExist())
                .andExpect(jsonPath("$.channel").value("WEB"))
                .andExpect(jsonPath("$.instructedAmount.amountMinor").value(134250))
                .andExpect(jsonPath("$.creditorAccount.kind").value("OVERSEAS"))
                .andExpect(jsonPath("$.creditorAccount.country").value("US"))
                .andExpect(jsonPath("$.creditorAccount.beneficiary.name").value("Anand Kumar"))
                .andExpect(jsonPath("$.creditorAccount.beneficiary.accountNumber").value("123456789012"))
                .andExpect(jsonPath("$.creditorAccount.bank.bic").value("CHASUS33"))
                .andExpect(jsonPath("$.creditorAccount.quoteId").value("fxq_1"))
                .andExpect(jsonPath("$.creditorAccount.creditAmount.currency").value("USD"))
                .andExpect(jsonPath("$.creditorAccount.creditAmount.amountMinor").value(100000))
                .andExpect(jsonPath("$.creditorAccount.chargeBearer").value("SHA"))
                .andExpect(jsonPath("$.creditorAccount.purposeCode").value("FAMT"))
                .andExpect(jsonPath("$.creditorAccount.accountNumber").doesNotExist())
                .andRespond(withStatus(HttpStatus.ACCEPTED).contentType(MediaType.APPLICATION_JSON).header("Idempotency-Replayed", "true")
                        .body("{\"paymentId\":\"" + PMT + "\",\"status\":\"PENDING\"}"));
        var o = new Overseas("US", Map.of("name", "Anand Kumar", "accountNumber", "123456789012"), Map.of("bic", "CHASUS33"), "fxq_1",
                Money.ofMinor("USD", 100000), "SHA", "FAMT", null);
        var started = adapter.start("bank-a", "C-1001", "k-1", new Start("SG_SWIFT_OUT", "100-200001-1", null, new Creditor(null, null, null, o),
                Money.ofMinor("SGD", 134250), null, null));
        assertThat(started.paymentId()).isEqualTo(PMT);
        assertThat(started.replay()).isTrue();
        server.verify();
    }

    @Test
    void anAccountOrderIsSentExactlyAsBefore() {
        server.expect(requestTo("http://process/process/v1/payments")).andExpect(jsonPath("$.creditorAccount.kind").doesNotExist())
                .andExpect(jsonPath("$.creditorAccount.accountNumber").value("0123456789")).andExpect(jsonPath("$.creditorAccount.country").doesNotExist())
                .andRespond(withStatus(HttpStatus.ACCEPTED).contentType(MediaType.APPLICATION_JSON).body("{\"paymentId\":\"" + PMT + "\",\"status\":\"PENDING\"}"));
        adapter.start("bank-a", "C-1001", "k-2", new Start("SG_FAST_ACCOUNT", "100-200001-1", null, new Creditor("0123456789", "DBSSSGSG", "Lim Mei Ling"),
                Money.ofMinor("SGD", 12000), null, null));
        server.verify();
    }

    @Test
    void aCaseReadOfAnOverseasPaymentShowsTheChannelTypeAndTheMaskedView() {
        server.expect(requestTo("http://process/process/v1/payments/" + PMT)).andRespond(withSuccess("""
                {"paymentId":"%s","status":"PENDING_AUTH","paymentType":"SG_SWIFT_OUT","debtorAccountId":"100-200001-1",
                 "instructedAmount":{"currency":"SGD","amountMinor":134250},"createdAt":"2026-12-10T09:00:00Z",
                 "authentication":{"kind":"SIGNING","reasonCode":"AUTH_REQUIRED"},
                 "overseasCreditor":{"country":"US","bank":"CHASUS33","nameMasked":"A*** K***","accountMasked":"***9012","quoteId":"fxq_1",
                                     "creditAmount":{"currency":"USD","amountMinor":100000}}}""".formatted(PMT), MediaType.APPLICATION_JSON));
        var s = adapter.find("bank-a", "C-1001", PMT).orElseThrow();
        assertThat(s.type()).isEqualTo("SG_SWIFT_OUT");
        assertThat(s.status()).isEqualTo(State.PENDING_AUTH);
        assertThat(s.overseas().nameMasked()).isEqualTo("A*** K***");
        assertThat(s.overseas().accountMasked()).isEqualTo("***9012");
        assertThat(s.overseas().creditAmount()).isEqualTo(Money.ofMinor("USD", 100000));
    }

    @Test
    void theCreditorReadGivesTheReferenceAndTheViewInOneCallAndNeverPrintsTheReference() {
        String digest = "OVERSEAS1:k1:e681809b5b67e9b1099bb34e8565210c9fab36a5fa3b04c252770139fbc1818b";
        server.expect(requestTo("http://process/process/v1/payments/" + PMT + "/creditor")).andRespond(withSuccess("""
                {"creditorRef":"%s","overseasCreditor":{"country":"US","bank":"CHASUS33","nameMasked":"A*** K***","accountMasked":"***9012"}}""".formatted(digest),
                MediaType.APPLICATION_JSON));
        var c = adapter.findCreditor("bank-a", "C-1001", PMT).orElseThrow();
        assertThat(c.creditorRef()).isEqualTo(digest);
        assertThat(c.overseas().country()).isEqualTo("US");
        assertThat(c.accountNumber()).isNull();
        assertThat(c.toString()).doesNotContain("e681809b");
        server.verify();
    }

    @Test
    void aProcessRefusalOfAnOverseasOrderKeepsOnlyItsCode() {
        server.expect(requestTo("http://process/process/v1/payments")).andRespond(withStatus(HttpStatus.UNPROCESSABLE_ENTITY).contentType(MediaType.APPLICATION_PROBLEM_JSON)
                .body("{\"code\":\"FX_QUOTE_EXPIRED\",\"detail\":\"quote fxq_1 of Anand Kumar expired\"}"));
        var o = new Overseas("US", Map.of("name", "Anand Kumar"), null, "fxq_1", Money.ofMinor("USD", 100000), "SHA", "FAMT", null);
        var e = org.junit.jupiter.api.Assertions.assertThrows(com.horus.bap.paymentsbff.application.port.out.PaymentProcess.Refused.class,
                () -> adapter.start("bank-a", "C-1001", "k-3", new Start("SG_SWIFT_OUT", "100-200001-1", null, new Creditor(null, null, null, o),
                        Money.ofMinor("SGD", 134250), null, null)));
        assertThat(e.code()).isEqualTo("FX_QUOTE_EXPIRED");
        assertThat(e.getMessage()).doesNotContain("Anand");
    }

    @Test
    void onlyTheNameCheckOutageIsPassedOnAsNotStartedEveryOther5xxStaysOpen() {
        var start = new Start("OWN_TRANSFER", "100-200001-1", "100-200002-2", null, Money.ofMinor("SGD", 100), null, null, null, null, null, null);
        assertThat(failure(start, "NAME_CHECK_UNAVAILABLE")).isInstanceOf(com.horus.bap.paymentsbff.application.port.out.PaymentProcess.Refused.class);
        assertThat(failure(start, "SERVICE_UNAVAILABLE")).isInstanceOf(com.horus.bap.paymentsbff.application.port.out.PaymentProcess.Unavailable.class);
    }

    private Throwable failure(Start start, String code) {
        server.reset();
        server.expect(requestTo("http://process/process/v1/payments")).andRespond(withStatus(HttpStatus.SERVICE_UNAVAILABLE)
                .contentType(MediaType.APPLICATION_PROBLEM_JSON).body("{\"status\":503,\"code\":\"" + code + "\"}"));
        return org.assertj.core.api.Assertions.catchThrowable(() -> adapter.start("bank-a", "C-1001", "k-1", start));
    }
}
