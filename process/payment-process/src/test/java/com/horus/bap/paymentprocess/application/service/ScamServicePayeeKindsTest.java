package com.horus.bap.paymentprocess.application.service;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

import com.horus.bap.commons.money.Money;
import com.horus.bap.paymentprocess.application.port.out.CaseStore;
import com.horus.bap.paymentprocess.application.port.out.DeviceGateway;
import com.horus.bap.paymentprocess.application.port.out.DownstreamUnavailableException;
import com.horus.bap.paymentprocess.application.port.out.FraudGateway;
import com.horus.bap.paymentprocess.application.port.out.PaymentsGateway;
import com.horus.bap.paymentprocess.application.port.out.PaymentsGateway.ProxyPayee;
import com.horus.bap.paymentprocess.domain.model.CallBackSchedule;
import com.horus.bap.paymentprocess.domain.model.CreditorKind;
import com.horus.bap.paymentprocess.domain.model.PaymentCase;
import com.horus.bap.paymentprocess.domain.model.PaymentTypeCatalog;
import com.horus.bap.paymentprocess.domain.model.PaymentTypeCatalog.Settings;
import java.time.Clock;
import java.time.Instant;
import java.time.LocalTime;
import java.time.ZoneId;
import java.time.ZoneOffset;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

/**
 * The scoring step sends each kind of payee to the fraud adapter as that kind (#717). Mei Ling (C-1001) pays SGD 500.00 with the scam stage
 * on, as in the bank profile. Before, every payee went as an account with {@code creditorAccountId}, which a PayNow payment, a bill or a QR
 * does not have, so the step failed and the payment never went on. The proxy value is personal data: it is read from payments for the
 * assessment and sent to the fraud adapter only; the facts, the case and every message built here never hold it.
 */
class ScamServicePayeeKindsTest {

    static final String T = "bank-a";
    static final String C = "C-1001";
    static final Instant NOW = Instant.parse("2026-12-28T04:00:00Z");
    static final Money AMOUNT = Money.ofMinor("SGD", 50000);
    static final String MOBILE = "+6591234567";
    static final String NRIC = "S1234567D";
    static final String UEN = "201912345K";

    /** What the fraud adapter was asked: the scheme, the value and the bank code of each call. */
    final List<String> asked = new ArrayList<>();
    final FraudGateway fraud = new FraudGateway() {
        @Override
        public Risk assess(String tenantId, String key, String partyId, String accountId, String bankCode, Money amount) {
            asked.add("ACCOUNT|" + accountId + "|" + bankCode);
            return new Risk(5, false, List.of());
        }

        @Override
        public Risk assessPayee(String tenantId, String key, String partyId, String scheme, String value, String bankCode, Money amount) {
            asked.add(scheme + "|" + value + "|" + bankCode);
            return new Risk(7, false, List.of());
        }

        @Override
        public Risk assessOverseas(String tenantId, String key, String partyId, String name, String bank, String country, Money amount) {
            asked.add("OVERSEAS|" + name + "|" + bank + "|" + country);
            return new Risk(9, false, List.of());
        }
    };
    final CaseStore cases = mock(CaseStore.class);
    final PaymentsGateway payments = mock(PaymentsGateway.class);
    final DeviceGateway devices = mock(DeviceGateway.class);
    ScamService service;

    @BeforeEach
    void setUp() {
        PaymentTypeCatalog types = new PaymentTypeCatalog(Map.of(
                "SG_FAST_ACCOUNT", new Settings("FAST_ACCOUNT", CreditorKind.OTHER_BANK_ACCOUNT),
                "OWN_TRANSFER", new Settings("OWN", CreditorKind.OWN_ACCOUNT),
                "SG_P2P", new Settings("PAYNOW", CreditorKind.PROXY),
                "SG_FAMILY_ALLOWANCE", new Settings("PAYNOW_MOBILE", CreditorKind.PROXY),
                "SG_BILL", new Settings("BILLER", CreditorKind.BILLER),
                "SG_XB_PAYNOW", new Settings("XB", CreditorKind.OVERSEAS, "PAYNOW_XB")));
        when(devices.deviceFacts(any(), any(), any())).thenReturn(Optional.empty());
        when(cases.countSince(any(), any(), any(), any(), any())).thenReturn(0);
        service = new ScamService(devices, fraud, null, null, cases, types, payments, Clock.fixed(NOW, ZoneOffset.UTC),
                new ScamService.Settings(true, 40, 70, 24, 4, 48, new CallBackSchedule(LocalTime.of(9, 0), LocalTime.of(20, 0), ZoneId.of("Asia/Singapore"))));
    }

    private void proxyCase(String id, String type, String lookupId) {
        when(cases.find(T, id)).thenReturn(Optional.of(PaymentCase.openProxy(T, id, C, type, "100-200001-1", lookupId, null, AMOUNT, null,
                "E2E" + id, "uetr-" + id, NOW)));
    }

    private void lookup(String lookupId, String customer, String status, String scheme, String value, String bank) {
        when(payments.proxyPayee(T, lookupId)).thenReturn(Optional.of(new ProxyPayee(lookupId, T, customer, status, scheme, value, bank)));
    }

    private void facts(String id, String type, String account, String bank) {
        service.facts(T, id, C, "dev_old", type, true, account, bank, AMOUNT);
    }

    @Test
    void aPayNowMobileNumberIsSentAsAMobileNumber() {
        proxyCase("p1", "SG_P2P", "lkp_1");
        lookup("lkp_1", C, "CONFIRMED", "MOBILE", MOBILE, null);
        facts("p1", "SG_P2P", "", "");
        assertThat(asked).containsExactly("MOBILE|" + MOBILE + "|null");
    }

    @Test
    void anNricProxyIsSentAsAnNric() {
        proxyCase("p2", "SG_P2P", "lkp_2");
        lookup("lkp_2", C, "CONFIRMED", "NRIC", NRIC, null);
        facts("p2", "SG_P2P", "", "");
        assertThat(asked).containsExactly("NRIC|" + NRIC + "|null");
    }

    @Test
    void aUenProxyIsSentAsAUen() {
        proxyCase("p3", "SG_P2P", "lkp_3");
        lookup("lkp_3", C, "CONFIRMED", "UEN", UEN, null);
        facts("p3", "SG_P2P", "", "");
        assertThat(asked).containsExactly("UEN|" + UEN + "|null");
    }

    @Test
    void aTypeABankAddsIsSentLikePayNow() {
        proxyCase("p4", "SG_FAMILY_ALLOWANCE", "lkp_4");
        lookup("lkp_4", C, "CONFIRMED", "MOBILE", MOBILE, null);
        facts("p4", "SG_FAMILY_ALLOWANCE", "", "");
        assertThat(asked).containsExactly("MOBILE|" + MOBILE + "|null");
    }

    @Test
    void aScannedQrToAProxyIsSentAsThatProxy() {
        when(cases.find(T, "p5")).thenReturn(Optional.of(PaymentCase.openProxy(T, "p5", C, "SG_P2P", "100-200001-1", "lkp_5", "qr_ref_1",
                AMOUNT, null, "E2Ep5", "uetr-p5", NOW)));
        lookup("lkp_5", C, "CONFIRMED", "UEN", UEN, null);
        facts("p5", "SG_P2P", "", "");
        assertThat(asked).containsExactly("UEN|" + UEN + "|null");
    }

    @Test
    void aBillIsSentAsABillerCode() {
        when(cases.find(T, "p6")).thenReturn(Optional.of(PaymentCase.openBiller(T, "p6", C, "SG_BILL", "100-200001-1", "SP-SERVICES",
                "REF-123456", AMOUNT, null, "E2Ep6", "uetr-p6", NOW)));
        facts("p6", "SG_BILL", "", "");
        assertThat(asked).containsExactly("BILLER|SP-SERVICES|null");
    }

    @Test
    void anAccountAtAnotherBankIsStillSentAsAnAccountWithItsBank() {
        facts("p7", "SG_FAST_ACCOUNT", "7171998877", "DBSSSGSG");
        assertThat(asked).containsExactly("ACCOUNT|7171998877|DBSSSGSG");
    }

    @Test
    void anOverseasBeneficiaryIsStillSentByNameAndCountry() {
        service.facts(T, "p8", C, "dev_old", "SG_XB_PAYNOW", true, "", null, "Maria Santos", "PH", AMOUNT);
        assertThat(asked).containsExactly("OVERSEAS|Maria Santos|null|PH");
    }

    @Test
    void aPaymentToAnOwnAccountIsNotScored() {
        facts("p9", "OWN_TRANSFER", "100-200002-1", "");
        assertThat(asked).isEmpty();
    }

    @Test
    void aPayeeThatCannotBeReadFailsTheStepAndSendsNothing() {
        proxyCase("p10", "SG_P2P", "lkp_10");
        when(payments.proxyPayee(T, "lkp_10")).thenReturn(Optional.empty());
        assertThatThrownBy(() -> facts("p10", "SG_P2P", "", "")).isInstanceOf(DownstreamUnavailableException.class);
        assertThat(asked).isEmpty();
    }

    @Test
    void aLookupOfAnotherCustomerOrNotConfirmedIsNotUsed() {
        proxyCase("p11", "SG_P2P", "lkp_11");
        lookup("lkp_11", "C-2002", "CONFIRMED", "MOBILE", MOBILE, null);
        assertThatThrownBy(() -> facts("p11", "SG_P2P", "", "")).isInstanceOf(DownstreamUnavailableException.class);
        proxyCase("p12", "SG_P2P", "lkp_12");
        lookup("lkp_12", C, "PENDING", "MOBILE", MOBILE, null);
        assertThatThrownBy(() -> facts("p12", "SG_P2P", "", "")).isInstanceOf(DownstreamUnavailableException.class);
        assertThat(asked).isEmpty();
    }

    @Test
    void theProxyValueIsInNoMessageAndNoFact() {
        proxyCase("p13", "SG_P2P", "lkp_13");
        lookup("lkp_13", "C-2002", "CONFIRMED", "NRIC", NRIC, null);
        assertThatThrownBy(() -> facts("p13", "SG_P2P", "", "")).satisfies(e -> {
            assertThat(String.valueOf(e.getMessage())).doesNotContain(NRIC);
            assertThat(e.toString()).doesNotContain(NRIC);
        });
        lookup("lkp_13", C, "CONFIRMED", "NRIC", NRIC, null);
        var facts = service.facts(T, "p13", C, "dev_old", "SG_P2P", true, "", "", AMOUNT);
        assertThat(facts.toString()).doesNotContain(NRIC);
        assertThat(payments.proxyPayee(T, "lkp_13").orElseThrow().toString()).doesNotContain(NRIC);
    }
}
