package com.horus.bap.paymentsbff;

import static com.atlassian.oai.validator.mockmvc.OpenApiValidationMatchers.openApi;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.verifyNoInteractions;
import static org.mockito.Mockito.when;
import static org.springframework.security.test.web.servlet.request.SecurityMockMvcRequestPostProcessors.jwt;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.header;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import com.horus.bap.commons.money.Money;
import com.horus.bap.commons.session.SessionStore;
import com.horus.bap.paymentsbff.application.port.out.MoneyLocksGateway;
import com.horus.bap.paymentsbff.application.port.out.MoneyLocksGateway.Locked;
import com.horus.bap.paymentsbff.application.port.out.PaymentProcess;
import com.horus.bap.paymentsbff.application.port.out.StepUpGateway;
import com.horus.bap.paymentsbff.application.port.out.StepUpGateway.Challenge;
import com.horus.bap.paymentsbff.application.port.out.StepUpGateway.Issued;
import com.horus.bap.paymentsbff.domain.model.MoneyLock;
import java.time.Instant;
import java.util.List;
import java.util.Map;
import org.junit.jupiter.api.Test;
import org.mockito.ArgumentCaptor;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.webmvc.test.autoconfigure.AutoConfigureMockMvc;
import org.springframework.http.MediaType;
import org.springframework.security.core.authority.SimpleGrantedAuthority;
import org.springframework.security.oauth2.jwt.JwtDecoder;
import org.springframework.test.context.bean.override.mockito.MockitoBean;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.request.RequestPostProcessor;

/** Money Lock routes (#308, screens 29 to 36) against the BFF OpenAPI. The payments service and iam are faked at their ports. */
@SpringBootTest(properties = {"spring.kafka.listener.auto-startup=false"})
@AutoConfigureMockMvc
class MoneyLocksBffApiTest {

    static final String SPEC = "api/openapi.yaml";
    static final String LOCK_ID = "lck_Qm9uZXNfYW5kX3N0b25lc19hbmRfd2F0ZXI";
    static final String ACCOUNT = "100-200001-1";
    static final String TOKEN = "sut_AAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAA";
    static final String LOCK_BODY = "{\"accountId\":\"" + ACCOUNT + "\",\"amount\":{\"currency\":\"SGD\",\"amountMinor\":500000}}";
    static final Instant AT = Instant.parse("2026-12-12T09:00:00Z");

    /** Satish locks S$5,000.00 of S$12,500.00: payments says S$7,500.00 is available. */
    static final MoneyLock LOCKED = new MoneyLock(LOCK_ID, ACCOUNT, Money.ofMinor("SGD", 500000), "LOCKED", AT, null, null,
            Money.ofMinor("SGD", 1250000), Money.ofMinor("SGD", 750000));
    static final MoneyLock UNLOCKING = new MoneyLock(LOCK_ID, ACCOUNT, Money.ofMinor("SGD", 500000), "UNLOCKING", AT,
            Instant.parse("2026-12-13T09:00:00Z"), Instant.parse("2026-12-15T09:00:00Z"), null, null);

    @Autowired MockMvc mvc;
    @MockitoBean MoneyLocksGateway payments;
    @MockitoBean StepUpGateway iam;
    @MockitoBean PaymentProcess process;
    @MockitoBean SessionStore store;
    @MockitoBean JwtDecoder decoder;

    static RequestPostProcessor customer(String id) {
        return jwt().jwt(j -> j.claim("tenant_id", "bank-a").claim("customer_id", id))
                .authorities(new SimpleGrantedAuthority("SCOPE_payments:write"), new SimpleGrantedAuthority("SCOPE_payments:read"));
    }

    @Test
    void satishLocksFiveThousandAndGetsTheLockBackWithTheLocation() throws Exception {
        when(payments.lock("bank-a", "C-1001", "k-1", ACCOUNT, Money.ofMinor("SGD", 500000))).thenReturn(new Locked(LOCKED, false));
        mvc.perform(post("/v1/payments/money-locks").with(customer("C-1001")).header("Idempotency-Key", "k-1")
                        .contentType(MediaType.APPLICATION_JSON).content(LOCK_BODY))
                .andExpect(status().isCreated()).andExpect(openApi().isValid(SPEC))
                .andExpect(header().string("Location", "/v1/payments/money-locks/" + LOCK_ID))
                .andExpect(jsonPath("$.status").value("LOCKED")).andExpect(jsonPath("$.amount.amountMinor").value(500000));
    }

    @Test
    void aReplayOfTheSameKeyIs200WithTheReplayHeader() throws Exception {
        when(payments.lock(any(), any(), eq("k-2"), any(), any())).thenReturn(new Locked(LOCKED, true));
        mvc.perform(post("/v1/payments/money-locks").with(customer("C-1001")).header("Idempotency-Key", "k-2")
                        .contentType(MediaType.APPLICATION_JSON).content(LOCK_BODY))
                .andExpect(status().isOk()).andExpect(openApi().isValid(SPEC)).andExpect(header().string("Idempotency-Replayed", "true"));
    }

    @Test
    void aBodyCannotNameAnotherCustomerOrTenant() throws Exception {
        when(payments.lock(eq("bank-a"), eq("C-1002"), any(), any(), any())).thenReturn(new Locked(LOCKED, false));
        mvc.perform(post("/v1/payments/money-locks").with(customer("C-1002")).header("Idempotency-Key", "k-3")
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(LOCK_BODY.replace("}}", "}, \"customerId\":\"C-1001\", \"tenantId\":\"bank-b\"}").replaceFirst("\\}$", "}")))
                .andExpect(status().isCreated());
        verify(payments, never()).lock(any(), eq("C-1001"), any(), any(), any());
        verify(payments, never()).lock(eq("bank-b"), any(), any(), any(), any());
    }

    @Test
    void anInvalidAmountIsRefusedWithoutCallingPayments() throws Exception {
        for (String bad : List.of("{}", "{\"accountId\":\"" + ACCOUNT + "\"}",
                "{\"accountId\":\"" + ACCOUNT + "\",\"amount\":{\"currency\":\"SGD\",\"amountMinor\":0}}",
                "{\"accountId\":\"" + ACCOUNT + "\",\"amount\":{\"currency\":\"sgd\",\"amountMinor\":100}}")) {
            mvc.perform(post("/v1/payments/money-locks").with(customer("C-1001")).header("Idempotency-Key", "k-4")
                    .contentType(MediaType.APPLICATION_JSON).content(bad)).andExpect(status().isUnprocessableContent());
        }
        verifyNoInteractions(payments);
    }

    @Test
    void lockRefusalsKeepTheirCodeAndShowOnlyTheBffsFixedWording() throws Exception {
        String[][] cases = {{"MONEY_LOCK_ALREADY_ON", "409", "Money Lock is already on for this account."},
            {"MONEY_LOCK_AMOUNT_EXCEEDS_AVAILABLE", "422", "That is more than you have available. Nothing was locked. Choose a smaller amount."},
            {"FEATURE_NOT_ENABLED", "404", "Money Lock is not available for you."}};
        int n = 0;
        for (String[] c : cases) {
            String who = "C-20" + n++;
            when(payments.lock(eq("bank-a"), eq(who), any(), any(), any()))
                    .thenThrow(new PaymentProcess.Refused(Integer.parseInt(c[1]), c[0], "upstream words, SGD 1,000 bank threshold, rule R7"));
            var r = mvc.perform(post("/v1/payments/money-locks").with(customer(who)).header("Idempotency-Key", "k-" + c[0])
                            .contentType(MediaType.APPLICATION_JSON).content(LOCK_BODY))
                    .andExpect(status().is(Integer.parseInt(c[1]))).andExpect(openApi().isValid(SPEC)).andExpect(jsonPath("$.code").value(c[0]))
                    .andExpect(jsonPath("$.detail").value(org.hamcrest.Matchers.not(org.hamcrest.Matchers.containsString("threshold"))));
            if (c[2] != null) {
                r.andExpect(jsonPath("$.detail").value(c[2]));
            }
        }
    }

    @Test
    void anUnknownRefusalCodeFromPaymentsBecomesPaymentDeclinedWithTheGenericText() throws Exception {
        when(payments.lock(eq("bank-a"), eq("C-3001"), any(), any(), any()))
                .thenThrow(new PaymentProcess.Refused(422, "MONEY_LOCK_RULE_R7_SCAM_SCORE_HIGH", "score 0.93 over threshold"));
        mvc.perform(post("/v1/payments/money-locks").with(customer("C-3001")).header("Idempotency-Key", "k-u")
                        .contentType(MediaType.APPLICATION_JSON).content(LOCK_BODY))
                .andExpect(status().isUnprocessableContent()).andExpect(jsonPath("$.code").value("PAYMENT_DECLINED"))
                .andExpect(jsonPath("$.detail").value("The payment could not be completed. No money moved. Please contact us if you need help."));
    }

    @Test
    void theListIsTheCustomersOwnAndShowsPaymentsAvailableFigureUnchanged() throws Exception {
        when(payments.list("bank-a", "C-1001")).thenReturn(List.of(LOCKED));
        when(payments.list("bank-a", "C-1002")).thenReturn(List.of());
        mvc.perform(get("/v1/payments/money-locks").with(customer("C-1001"))).andExpect(status().isOk()).andExpect(openApi().isValid(SPEC))
                .andExpect(header().string("Cache-Control", "no-store"))
                .andExpect(jsonPath("$.locks[0].lockId").value(LOCK_ID))
                .andExpect(jsonPath("$.locks[0].balance.amountMinor").value(1250000))
                .andExpect(jsonPath("$.locks[0].availableBalance.amountMinor").value(750000));
        mvc.perform(get("/v1/payments/money-locks").with(customer("C-1002"))).andExpect(jsonPath("$.locks.length()").value(0));
    }

    @Test
    void satishAsksToUnlockWithAStepUpAndSeesWhenTheMoneyIsFreed() throws Exception {
        when(payments.requestUnlock("bank-a", "C-1001", "u-1", LOCK_ID, TOKEN)).thenReturn(new Locked(UNLOCKING, false));
        mvc.perform(post("/v1/payments/money-locks/" + LOCK_ID + ":request-unlock").with(customer("C-1001")).header("Idempotency-Key", "u-1")
                        .contentType(MediaType.APPLICATION_JSON).content("{\"stepUpToken\":\"" + TOKEN + "\"}"))
                .andExpect(status().isOk()).andExpect(openApi().isValid(SPEC))
                .andExpect(jsonPath("$.status").value("UNLOCKING")).andExpect(jsonPath("$.unlockAt").value("2026-12-15T09:00:00Z"));
    }

    @Test
    void unlockWithoutAStepUpTokenIsRefusedAndPaymentsIsNotCalled() throws Exception {
        for (String body : List.of("{}", "{\"stepUpToken\":\"\"}", "{\"stepUpToken\":\"  \"}")) {
            mvc.perform(post("/v1/payments/money-locks/" + LOCK_ID + ":request-unlock").with(customer("C-1001")).header("Idempotency-Key", "u-2")
                            .contentType(MediaType.APPLICATION_JSON).content(body))
                    .andExpect(status().isUnprocessableContent()).andExpect(jsonPath("$.code").value("STEP_UP_REQUIRED"));
        }
        mvc.perform(post("/v1/payments/money-locks/" + LOCK_ID + ":request-unlock").with(customer("C-1001")).header("Idempotency-Key", "u-2"))
                .andExpect(status().isUnprocessableContent()).andExpect(jsonPath("$.code").value("STEP_UP_REQUIRED"));
        verify(payments, never()).requestUnlock(any(), any(), any(), any(), any());
    }

    @Test
    void refusedUnlockAttemptsCountAgainstThePerCustomerLimit() throws Exception {
        when(payments.requestUnlock(eq("bank-a"), eq("C-4001"), any(), any(), any()))
                .thenThrow(new PaymentProcess.Refused(422, "STEP_UP_INVALID", "iam said: wrong binding"));
        for (int i = 0; i < 5; i++) {
            mvc.perform(post("/v1/payments/money-locks/" + LOCK_ID + ":request-unlock").with(customer("C-4001")).header("Idempotency-Key", "r" + i)
                            .contentType(MediaType.APPLICATION_JSON).content("{\"stepUpToken\":\"" + TOKEN + "\"}"))
                    .andExpect(status().isUnprocessableContent()).andExpect(jsonPath("$.code").value("STEP_UP_INVALID"));
        }
        // five wrong tokens used the allowance: the sixth is stopped here and never reaches payments
        mvc.perform(post("/v1/payments/money-locks/" + LOCK_ID + ":request-unlock").with(customer("C-4001")).header("Idempotency-Key", "r5")
                        .contentType(MediaType.APPLICATION_JSON).content("{\"stepUpToken\":\"" + TOKEN + "\"}"))
                .andExpect(status().isTooManyRequests()).andExpect(openApi().isValid(SPEC)).andExpect(header().exists("Retry-After"))
                .andExpect(jsonPath("$.code").value("STEP_UP_RATE_LIMITED"));
        verify(payments, org.mockito.Mockito.times(5)).requestUnlock(eq("bank-a"), eq("C-4001"), any(), any(), any());
    }

    @Test
    void replaysOfTheSameUnlockKeyDoNotSpendTheBudgetButFreshAttemptsDo() throws Exception {
        when(payments.requestUnlock(eq("bank-a"), eq("C-4002"), any(), any(), any())).thenReturn(new Locked(UNLOCKING, true));
        // Satish's app retries one request ten times on a bad network: payments answers each from its stored result
        for (int i = 0; i < 10; i++) {
            mvc.perform(post("/v1/payments/money-locks/" + LOCK_ID + ":request-unlock").with(customer("C-4002")).header("Idempotency-Key", "same")
                    .contentType(MediaType.APPLICATION_JSON).content("{\"stepUpToken\":\"" + TOKEN + "\"}")).andExpect(status().isOk());
        }
        // the whole allowance of five is still there for fresh keys
        when(payments.requestUnlock(eq("bank-a"), eq("C-4002"), any(), any(), any())).thenReturn(new Locked(UNLOCKING, false));
        for (int i = 0; i < 5; i++) {
            mvc.perform(post("/v1/payments/money-locks/" + LOCK_ID + ":request-unlock").with(customer("C-4002")).header("Idempotency-Key", "s" + i)
                    .contentType(MediaType.APPLICATION_JSON).content("{\"stepUpToken\":\"" + TOKEN + "\"}")).andExpect(status().isOk());
        }
        mvc.perform(post("/v1/payments/money-locks/" + LOCK_ID + ":request-unlock").with(customer("C-4002")).header("Idempotency-Key", "s5")
                        .contentType(MediaType.APPLICATION_JSON).content("{\"stepUpToken\":\"" + TOKEN + "\"}"))
                .andExpect(status().isTooManyRequests()).andExpect(jsonPath("$.code").value("STEP_UP_RATE_LIMITED"));
    }

    @Test
    void anAccountWithNoLockShowsItsAvailableAmountFromARoute() throws Exception {
        when(payments.availability("bank-a", "C-5001", ACCOUNT))
                .thenReturn(new com.horus.bap.paymentsbff.domain.model.MoneyLockAvailability(ACCOUNT, Money.ofMinor("SGD", 1250000), Money.ofMinor("SGD", 1250000)));
        mvc.perform(get("/v1/payments/money-locks/availability").param("accountId", ACCOUNT).with(customer("C-5001")))
                .andExpect(status().isOk()).andExpect(openApi().isValid(SPEC)).andExpect(header().string("Cache-Control", "no-store"))
                .andExpect(jsonPath("$.availableBalance.amountMinor").value(1250000)).andExpect(jsonPath("$.balance.amountMinor").value(1250000));
        when(payments.availability("bank-a", "C-5002", ACCOUNT)).thenThrow(new PaymentProcess.Refused(404, "ACCOUNT_NOT_FOUND", "x"));
        mvc.perform(get("/v1/payments/money-locks/availability").param("accountId", ACCOUNT).with(customer("C-5002")))
                .andExpect(status().isNotFound()).andExpect(openApi().isValid(SPEC)).andExpect(jsonPath("$.code").value("ACCOUNT_NOT_FOUND"));
        mvc.perform(get("/v1/payments/money-locks/availability").param("accountId", " ").with(customer("C-5001")))
                .andExpect(status().isUnprocessableContent());
    }

    @Test
    void aReleasedLockCanBeReadAndAnotherCustomersIs404() throws Exception {
        MoneyLock released = new MoneyLock(LOCK_ID, ACCOUNT, Money.ofMinor("SGD", 500000), "RELEASED", AT,
                Instant.parse("2026-12-13T09:00:00Z"), Instant.parse("2026-12-15T09:00:00Z"), null, null);
        when(payments.read("bank-a", "C-1001", LOCK_ID)).thenReturn(released);
        when(payments.read("bank-a", "C-1002", LOCK_ID)).thenThrow(new PaymentProcess.Refused(404, "MONEY_LOCK_NOT_FOUND", "x"));
        mvc.perform(get("/v1/payments/money-locks/" + LOCK_ID).with(customer("C-1001"))).andExpect(status().isOk())
                .andExpect(openApi().isValid(SPEC)).andExpect(jsonPath("$.status").value("RELEASED"));
        mvc.perform(get("/v1/payments/money-locks/" + LOCK_ID).with(customer("C-1002"))).andExpect(status().isNotFound())
                .andExpect(openApi().isValid(SPEC)).andExpect(jsonPath("$.code").value("MONEY_LOCK_NOT_FOUND"));
        mvc.perform(get("/v1/payments/money-locks/not-a-lock").with(customer("C-1001"))).andExpect(status().isNotFound())
                .andExpect(jsonPath("$.code").value("MONEY_LOCK_NOT_FOUND"));
    }

    @Test
    void theUnlockWaitIsKnownBeforeTheRequestFromTheProfile() throws Exception {
        when(payments.unlockWaitHours("bank-a", "C-1001")).thenReturn(48L);
        mvc.perform(get("/v1/payments/money-locks/policy").with(customer("C-1001"))).andExpect(status().isOk())
                .andExpect(openApi().isValid(SPEC)).andExpect(jsonPath("$.unlockWaitHours").value(48));
    }

    static MoneyLock lockAt(String id, String lockedAt) {
        return new MoneyLock("lck_" + id, ACCOUNT, Money.ofMinor("SGD", 100000), "LOCKED", Instant.parse(lockedAt), null, null, null, null);
    }

    @Test
    void theListIsPagedWithAnOpaqueCursor() throws Exception {
        MoneyLock a = lockAt("AAAAAAAAAAAAAAAAAAAAAAAA", "2026-12-10T09:00:00Z");
        MoneyLock b = lockAt("BBBBBBBBBBBBBBBBBBBBBBBB", "2026-12-11T09:00:00Z");
        MoneyLock c = lockAt("CCCCCCCCCCCCCCCCCCCCCCCC", "2026-12-12T09:00:00Z");
        when(payments.list("bank-a", "C-6001")).thenReturn(List.of(c, a, b));
        String first = mvc.perform(get("/v1/payments/money-locks").param("limit", "2").with(customer("C-6001"))).andExpect(status().isOk())
                .andExpect(openApi().isValid(SPEC)).andExpect(jsonPath("$.locks.length()").value(2)).andExpect(jsonPath("$.locks[0].lockId").value(a.lockId()))
                .andExpect(jsonPath("$.nextCursor").exists()).andReturn().getResponse().getContentAsString();
        String cursor = com.jayway.jsonpath.JsonPath.read(first, "$.nextCursor");
        mvc.perform(get("/v1/payments/money-locks").param("limit", "2").param("cursor", cursor).with(customer("C-6001")))
                .andExpect(status().isOk()).andExpect(openApi().isValid(SPEC)).andExpect(jsonPath("$.locks.length()").value(1))
                .andExpect(jsonPath("$.locks[0].lockId").value(c.lockId())).andExpect(jsonPath("$.nextCursor").doesNotExist());
        mvc.perform(get("/v1/payments/money-locks").param("cursor", "bogus!").with(customer("C-6001"))).andExpect(status().isUnprocessableContent());
        mvc.perform(get("/v1/payments/money-locks").param("limit", "21").with(customer("C-6001"))).andExpect(status().is4xxClientError());
    }

    @Test
    void aLockChangingBetweenPagesSkipsAndRepeatsNothing() throws Exception {
        MoneyLock a = lockAt("AAAAAAAAAAAAAAAAAAAAAAAA", "2026-12-10T09:00:00Z");
        MoneyLock b = lockAt("BBBBBBBBBBBBBBBBBBBBBBBB", "2026-12-11T09:00:00Z");
        MoneyLock c = lockAt("CCCCCCCCCCCCCCCCCCCCCCCC", "2026-12-12T09:00:00Z");
        MoneyLock d = lockAt("DDDDDDDDDDDDDDDDDDDDDDDD", "2026-12-13T09:00:00Z");
        when(payments.list("bank-a", "C-6003")).thenReturn(List.of(a, b, c, d));
        String first = mvc.perform(get("/v1/payments/money-locks").param("limit", "2").with(customer("C-6003"))).andExpect(status().isOk())
                .andReturn().getResponse().getContentAsString();
        String cursor = com.jayway.jsonpath.JsonPath.read(first, "$.nextCursor");
        // the first lock is released and the page's last lock too, between the two requests: with an offset, c would be skipped
        when(payments.list("bank-a", "C-6003")).thenReturn(List.of(c, d));
        mvc.perform(get("/v1/payments/money-locks").param("limit", "2").param("cursor", cursor).with(customer("C-6003")))
                .andExpect(status().isOk()).andExpect(jsonPath("$.locks.length()").value(2)).andExpect(jsonPath("$.locks[0].lockId").value(c.lockId()))
                .andExpect(jsonPath("$.locks[1].lockId").value(d.lockId())).andExpect(jsonPath("$.nextCursor").doesNotExist());
    }

    @Test
    void aCursorIsGoodOnlyForTheCustomerItWasIssuedTo() throws Exception {
        when(payments.list("bank-a", "C-6004")).thenReturn(List.of(lockAt("AAAAAAAAAAAAAAAAAAAAAAAA", "2026-12-10T09:00:00Z"),
                lockAt("BBBBBBBBBBBBBBBBBBBBBBBB", "2026-12-11T09:00:00Z")));
        String first = mvc.perform(get("/v1/payments/money-locks").param("limit", "1").with(customer("C-6004"))).andExpect(status().isOk())
                .andReturn().getResponse().getContentAsString();
        String cursor = com.jayway.jsonpath.JsonPath.read(first, "$.nextCursor");
        mvc.perform(get("/v1/payments/money-locks").param("cursor", cursor).with(customer("C-6005")))
                .andExpect(status().isUnprocessableContent()).andExpect(jsonPath("$.code").value("VALIDATION_FAILED"));
    }

    @Test
    void anotherCustomersLockAndAMalformedIdAreTheSame404() throws Exception {
        when(payments.cancelUnlock("bank-a", "C-1002", "c-1", LOCK_ID)).thenThrow(new PaymentProcess.Refused(404, "MONEY_LOCK_NOT_FOUND", "x"));
        mvc.perform(post("/v1/payments/money-locks/" + LOCK_ID + ":cancel-unlock").with(customer("C-1002")).header("Idempotency-Key", "c-1"))
                .andExpect(status().isNotFound()).andExpect(openApi().isValid(SPEC)).andExpect(jsonPath("$.code").value("MONEY_LOCK_NOT_FOUND"));
        when(payments.requestUnlock("bank-a", "C-1002", "u-3", LOCK_ID, TOKEN)).thenThrow(new PaymentProcess.Refused(404, "MONEY_LOCK_NOT_FOUND", "x"));
        mvc.perform(post("/v1/payments/money-locks/" + LOCK_ID + ":request-unlock").with(customer("C-1002")).header("Idempotency-Key", "u-3")
                        .contentType(MediaType.APPLICATION_JSON).content("{\"stepUpToken\":\"" + TOKEN + "\"}"))
                .andExpect(status().isNotFound()).andExpect(jsonPath("$.code").value("MONEY_LOCK_NOT_FOUND"));
        mvc.perform(post("/v1/payments/money-locks/lck_short:cancel-unlock").with(customer("C-1002")).header("Idempotency-Key", "c-2"))
                .andExpect(status().isNotFound()).andExpect(jsonPath("$.code").value("MONEY_LOCK_NOT_FOUND"));
    }

    @Test
    void keepingTheMoneyLockedNeedsNoStepUp() throws Exception {
        when(payments.cancelUnlock("bank-a", "C-1001", "c-3", LOCK_ID)).thenReturn(new Locked(LOCKED, false));
        mvc.perform(post("/v1/payments/money-locks/" + LOCK_ID + ":cancel-unlock").with(customer("C-1001")).header("Idempotency-Key", "c-3"))
                .andExpect(status().isOk()).andExpect(openApi().isValid(SPEC)).andExpect(jsonPath("$.status").value("LOCKED"));
        verifyNoInteractions(iam);
    }

    @Test
    void aCancelAfterTheWaitIsAConflictWithFixedWording() throws Exception {
        when(payments.cancelUnlock(eq("bank-a"), eq("C-1001"), eq("c-4"), any()))
                .thenThrow(new PaymentProcess.Refused(409, "MONEY_LOCK_STATE_CONFLICT", "unlockAt 2026-12-15 passed"));
        mvc.perform(post("/v1/payments/money-locks/" + LOCK_ID + ":cancel-unlock").with(customer("C-1001")).header("Idempotency-Key", "c-4"))
                .andExpect(status().isConflict()).andExpect(openApi().isValid(SPEC)).andExpect(jsonPath("$.code").value("MONEY_LOCK_STATE_CONFLICT"))
                .andExpect(jsonPath("$.detail").value("This Money Lock has changed. Open Money Lock to see where it stands."));
    }

    @Test
    void theUnlockStepUpIsBoundToTheStoredLockNotToWhatTheAppSent() throws Exception {
        when(payments.list("bank-a", "C-1001")).thenReturn(List.of(LOCKED));
        when(iam.challenge(anyString(), anyString(), anyString(), anyString(), any(), any(), any()))
                .thenReturn(new Issued(new Challenge("sup_01JZ9K3Q7M8T3V5R4N6P2B1CFA", "MONEY_LOCK_UNLOCK", "PASSKEY", "PENDING",
                        Instant.parse("2026-12-13T09:03:00Z"), 5, Map.of()), false));
        mvc.perform(post("/v1/payments/step-ups").with(customer("C-1001")).header("Idempotency-Key", "s-1")
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"action\":\"MONEY_LOCK_UNLOCK\",\"binding\":{\"lockId\":\"" + LOCK_ID + "\",\"amountMinor\":\"1\",\"currency\":\"SGD\"}}"))
                .andExpect(status().isCreated());
        @SuppressWarnings("unchecked")
        ArgumentCaptor<Map<String, String>> binding = ArgumentCaptor.forClass(Map.class);
        verify(iam).challenge(eq("bank-a"), eq("C-1001"), eq("s-1"), eq("MONEY_LOCK_UNLOCK"), any(), binding.capture(), any());
        org.assertj.core.api.Assertions.assertThat(binding.getValue())
                .containsEntry("lockId", LOCK_ID).containsEntry("accountId", ACCOUNT).containsEntry("currency", "SGD").containsEntry("amountMinor", "500000");
    }

    @Test
    void aStepUpForSomeoneElsesLockIsRefusedAsNotFound() throws Exception {
        when(payments.list("bank-a", "C-1002")).thenReturn(List.of());
        mvc.perform(post("/v1/payments/step-ups").with(customer("C-1002")).header("Idempotency-Key", "s-2")
                        .contentType(MediaType.APPLICATION_JSON).content("{\"action\":\"MONEY_LOCK_UNLOCK\",\"binding\":{\"lockId\":\"" + LOCK_ID + "\"}}"))
                .andExpect(status().isNotFound()).andExpect(jsonPath("$.code").value("MONEY_LOCK_NOT_FOUND"));
        verifyNoInteractions(iam);
    }

    @Test
    void anUnreachablePaymentsServiceIs503() throws Exception {
        when(payments.list("bank-a", "C-5001")).thenThrow(new PaymentProcess.Unavailable("down", null));
        mvc.perform(get("/v1/payments/money-locks").with(customer("C-5001"))).andExpect(status().isServiceUnavailable()).andExpect(openApi().isValid(SPEC));
    }
}
