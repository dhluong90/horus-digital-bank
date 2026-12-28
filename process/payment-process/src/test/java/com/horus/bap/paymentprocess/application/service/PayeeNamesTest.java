package com.horus.bap.paymentprocess.application.service;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.verifyNoInteractions;
import static org.mockito.Mockito.when;

import com.horus.bap.commons.money.Money;
import com.horus.bap.paymentprocess.application.port.in.PaymentUseCase.StartPayment;
import com.horus.bap.paymentprocess.application.port.out.CustomerGateway;
import com.horus.bap.paymentprocess.application.port.out.CustomerGateway.PayeeFacts;
import com.horus.bap.paymentprocess.application.port.out.DownstreamUnavailableException;
import com.horus.bap.paymentprocess.application.port.out.NameCheckUnavailableException;
import com.horus.bap.paymentprocess.application.port.out.PaymentsGateway;
import com.horus.bap.paymentprocess.application.port.out.PaymentsGateway.KnownAs;
import com.horus.bap.paymentprocess.application.port.out.PaymentsGateway.OwnBankName;
import com.horus.bap.paymentprocess.application.port.out.PaymentsGateway.ProxyPayee;
import com.horus.bap.paymentprocess.application.port.out.PaymentsGateway.ProxyRegisteredName;
import com.horus.bap.paymentprocess.domain.model.ExternalCreditor;
import com.horus.bap.paymentprocess.domain.model.OverseasCreditor;
import com.horus.bap.paymentprocess.domain.model.ScheduleSpec;
import java.time.Clock;
import java.time.Instant;
import java.time.ZoneOffset;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import org.junit.jupiter.api.Test;

/** Satish (C-1001) pays Rohan Nair at this bank and Rohan Kapoor in India: the bank fills in the full name, whoever sends what (#744). */
class PayeeNamesTest {

    private static final Instant NOW = Instant.parse("2026-12-28T02:00:00Z");
    private static final String ROHAN = "100-300001-5";
    private static final String INDIA = "+919876543210";

    private final PaymentsGateway payments = mock(PaymentsGateway.class);
    private final CustomerGateway customers = mock(CustomerGateway.class);
    private final PayeeNames names = new PayeeNames(payments, customers, Set.of("HORUSSGSG"), Clock.fixed(NOW, ZoneOffset.UTC));

    private static StartPayment pay(ExternalCreditor to, String payeeId, ScheduleSpec schedule) {
        StartPayment c = mock(StartPayment.class);
        when(c.tenantId()).thenReturn("bank-a");
        when(c.customerId()).thenReturn("C-1001");
        when(c.creditorAccount()).thenReturn(to);
        when(c.payeeId()).thenReturn(payeeId);
        when(c.schedule()).thenReturn(schedule);
        return c;
    }

    private static StartPayment payRohan(String payeeId) {
        return pay(ExternalCreditor.unnamed(ROHAN, "HORUSSGSG"), payeeId, null);
    }

    private void answers(KnownAs knownAs, OwnBankName answer) {
        when(payments.ownBankName("bank-a", "C-1001", ROHAN, knownAs)).thenReturn(answer);
    }

    private static void refused(org.assertj.core.api.ThrowableAssert.ThrowingCallable call, String code) {
        assertThatThrownBy(call).isInstanceOfSatisfying(PaymentFailure.class, e -> assertThat(e.code()).isEqualTo(code))
                .hasMessageNotContaining("Rohan");
    }

    @Test
    void anAccountAtThisBankGetsTheFullNameOfTheCheck() {
        answers(null, new OwnBankName("Rohan Nair", null));
        assertThat(names.named(payRohan(null)).name()).isEqualTo("Rohan Nair");
    }

    @Test
    void anotherSpellingOfTheBanksCodeIsStillThisBank() {
        assertThat(names.ownBank("horussgsg")).isTrue();
        assertThat(names.ownBank("DBSSSGSG")).isFalse();
        assertThat(names.ownBank(null)).isFalse();
    }

    @Test
    void aTypedNameForAnotherBankStaysAndNothingIsRead() {
        ExternalCreditor lim = ExternalCreditor.of("0123456789", "DBSSSGSG", "Lim Mei Ling");
        assertThat(names.named(pay(lim, null, null))).isSameAs(lim);
        refused(() -> names.named(pay(ExternalCreditor.unnamed("0123456789", "DBSSSGSG"), null, null)), "VALIDATION_FAILED");
        verifyNoInteractions(payments);
    }

    @Test
    void onlyTheCustomersOwnRecordOfThisVeryAccountMakesASavedPayee() {
        answers(KnownAs.SAVED_PAYEE, new OwnBankName("Rohan Nair", null));
        answers(null, new OwnBankName(null, "NAME_CHECK_REQUIRED"));

        saved("C-1001", ROHAN, "HORUSSGSG");
        assertThat(names.named(payRohan("pye_1")).name()).isEqualTo("Rohan Nair");
        saved("C-2002", ROHAN, "HORUSSGSG");
        refused(() -> names.named(payRohan("pye_1")), "NAME_CHECK_REQUIRED");
        saved("C-1001", "100-300002-3", "HORUSSGSG");
        refused(() -> names.named(payRohan("pye_1")), "NAME_CHECK_REQUIRED");
        saved("C-1001", ROHAN, "DBSSSGSG");
        refused(() -> names.named(payRohan("pye_1")), "NAME_CHECK_REQUIRED");
        when(customers.payeeFacts("bank-a", "C-1001", "pye_1")).thenReturn(Optional.empty());
        refused(() -> names.named(payRohan("pye_1")), "NAME_CHECK_REQUIRED");
    }

    private void saved(String owner, String account, String bank) {
        when(customers.payeeFacts("bank-a", "C-1001", "pye_1")).thenReturn(Optional.of(new PayeeFacts("pye_1", owner, false, account, bank, null)));
    }

    @Test
    void aPaymentOfAPlanIsKnownAndADayInTheFutureAloneIsNot() {
        answers(KnownAs.PLAN, new OwnBankName("Rohan Nair", null));
        answers(null, new OwnBankName(null, "NAME_CHECK_REQUIRED"));
        ScheduleSpec plan = mock(ScheduleSpec.class);
        when(plan.standingInstructionId()).thenReturn("sti_1");
        assertThat(names.named(pay(ExternalCreditor.unnamed(ROHAN, "HORUSSGSG"), null, plan)).name()).isEqualTo("Rohan Nair");
        refused(() -> names.named(pay(ExternalCreditor.unnamed(ROHAN, "HORUSSGSG"), null, mock(ScheduleSpec.class))), "NAME_CHECK_REQUIRED");
    }

    @Test
    void aClosedAccountIsRefusedAndABankThatCannotAnswerIsNot() {
        answers(null, new OwnBankName(null, "ACCOUNT_NAME_UNAVAILABLE"));
        refused(() -> names.named(payRohan(null)), "CREDITOR_ACCOUNT_INVALID");

        when(payments.ownBankName(any(), any(), any(), any())).thenThrow(new DownstreamUnavailableException("down", null));
        assertThatThrownBy(() -> names.named(payRohan(null))).isInstanceOf(NameCheckUnavailableException.class);
    }

    @Test
    void aNameTheBankCannotScreenIsRefusedWithoutShowingIt() {
        for (String bad : new String[] {null, " ", "Rohan N***", "Rohan\nNair"}) {
            answers(null, new OwnBankName(bad, null));
            refused(() -> names.named(payRohan(null)), "SCREENING_NAME_UNAVAILABLE");
        }
    }

    // ---- a PayNow link abroad ------------------------------------------------------------------------------------------

    private static OverseasCreditor india(String typedName) {
        Map<String, Object> proxy = Map.of("method", "XB_PROXY", "value", INDIA);
        return OverseasCreditor.of("IN", typedName == null ? Map.of("proxy", proxy) : Map.of("name", typedName, "proxy", proxy), null, "fxq_1",
                Money.ofMinor("INR", 637_200), "SHA", null, "pxl_1");
    }

    private void check(String tenant, String party, String status, Instant expires, String name, String value) {
        when(payments.proxyRegisteredName("bank-a", "pxl_1")).thenReturn(Optional.of(new ProxyRegisteredName("pxl_1", tenant, party, status, expires, name)));
        when(payments.proxyPayee("bank-a", "pxl_1")).thenReturn(Optional.of(new ProxyPayee("pxl_1", tenant, party, status, "XB_PROXY", value, null)));
    }

    private String nameOf(OverseasCreditor c) {
        return (String) names.named("bank-a", "C-1001", c).beneficiary().get("name");
    }

    @Test
    void aPayNowLinkAbroadGetsTheRegisteredNameWhateverTheRequestSays() {
        check("bank-a", "C-1001", "CONFIRMED", NOW.plusSeconds(60), "Rohan Kapoor", INDIA);
        assertThat(nameOf(india(null))).isEqualTo("Rohan Kapoor");
        assertThat(nameOf(india("Someone Else"))).isEqualTo("Rohan Kapoor");
    }

    @Test
    void aCheckOfAnotherCustomerTenantOrPayeeIsNotUsed() {
        check("bank-a", "C-2002", "CONFIRMED", NOW.plusSeconds(60), "Rohan Kapoor", INDIA);
        refused(() -> nameOf(india(null)), "PROXY_LOOKUP_MISMATCH");
        check("bank-b", "C-1001", "CONFIRMED", NOW.plusSeconds(60), "Rohan Kapoor", INDIA);
        refused(() -> nameOf(india(null)), "PROXY_LOOKUP_MISMATCH");
        check("bank-a", "C-1001", "CONFIRMED", NOW.plusSeconds(60), "Rohan Kapoor", "+919999999999");
        refused(() -> nameOf(india(null)), "PROXY_LOOKUP_MISMATCH");
        when(payments.proxyRegisteredName("bank-a", "pxl_1")).thenReturn(Optional.empty());
        refused(() -> nameOf(india(null)), "PROXY_LOOKUP_MISMATCH");
    }

    @Test
    void anExpiredCheckOrOneWithoutANameIsRefused() {
        check("bank-a", "C-1001", "CONFIRMED", NOW, "Rohan Kapoor", INDIA);
        refused(() -> nameOf(india(null)), "PROXY_LOOKUP_EXPIRED");
        check("bank-a", "C-1001", "CONFIRMED", NOW.plusSeconds(60), null, INDIA);
        refused(() -> nameOf(india(null)), "SCREENING_NAME_UNAVAILABLE");
    }

    @Test
    void anAccountAbroadKeepsItsTypedName() {
        OverseasCreditor jane = OverseasCreditor.of("US", Map.of("name", "Jane Smith", "accountNumber", "123456789012"), Map.of("bic", "CHASUS33"),
                "fxq_1", Money.ofMinor("USD", 100_000), "SHA", null, null);
        assertThat(names.named("bank-a", "C-1001", jane)).isSameAs(jane);
        verifyNoInteractions(payments);
    }

    @Test
    void theAccountValidationKnowsEveryCodeOfTheBankFromTheSameSetting() {
        PayeeNames twoCodes = new PayeeNames(payments, customers, java.util.List.of("BANKBSGX", "BANKBSGY"), Clock.systemUTC());
        var validation = new AccountValidationService(null, customers, payments, null, twoCodes, "BANKBSGX");
        for (String code : new String[] {"BANKBSGY", "HORUSSGSG"}) {
            when(payments.fastParticipant("bank-a", code)).thenReturn(Optional.of(
                    new PaymentsGateway.FastParticipant(code, "A bank", code, "[0-9]{10}", 10, 10, true)));
            assertThat(validation.validateFastParticipant("bank-a", code, "0123456789").onUs()).as(code).isEqualTo(code.startsWith("BANKB"));
        }
    }
}
