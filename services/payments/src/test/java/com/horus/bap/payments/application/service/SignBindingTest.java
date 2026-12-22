package com.horus.bap.payments.application.service;

import static org.assertj.core.api.Assertions.assertThat;

import com.horus.bap.commons.money.Money;
import com.horus.bap.payments.domain.model.v2.PaymentOrderV2;
import java.time.Instant;
import java.time.LocalDate;
import java.util.Map;
import org.junit.jupiter.api.Test;

/** The facts of a signature come from the stored order only (#381); the iam key is bounded and unique per sign call. */
class SignBindingTest {

    private static PaymentOrderV2 order(Map<String, Object> creditor) {
        return PaymentOrderV2.create("bank-a", "pmt_01JD00000000000000000000S1", "INTERNAL_TRANSFER", "C-1001", null, "100-200001-1",
                Money.ofMinor("SGD", 100000), creditor, null, null, "7c9e6679-7425-40de-944b-e07fc1f90ae7", "E2E-S1", null,
                LocalDate.of(2026, 12, 11), Instant.parse("2026-12-11T09:00:00Z"));
    }

    @Test
    void aTransferToRohanAtThisBankBindsHisAccountAndTheStoredAmount() {
        assertThat(SignBinding.of(order(Map.of("kind", "ACCOUNT", "accountNumber", "100-300001-1")))).isEqualTo(Map.of(
                "paymentId", "pmt_01JD00000000000000000000S1", "debtorAccountId", "100-200001-1", "creditorRef", "100-300001-1",
                "currency", "SGD", "amountMinor", "100000"));
    }

    @Test
    void theCreditorRefNamesWhereTheMoneyGoesForEveryKind() {
        assertThat(SignBinding.creditorRef(order(Map.of("kind", "ACCOUNT", "accountNumber", "0123456789", "bankCode", "DBSSSGSG"))))
                .isEqualTo("DBSSSGSG:0123456789");
        assertThat(SignBinding.creditorRef(order(Map.of("kind", "PROXY", "proxyLookupId", "pxl_01JZ9K3Q7M8T3V5R4N6P2B1CFB"))))
                .isEqualTo("pxl_01JZ9K3Q7M8T3V5R4N6P2B1CFB");
        assertThat(SignBinding.creditorRef(order(Map.of("kind", "BILLER", "billerCode", "SPSERVICES")))).isEqualTo("SPSERVICES");
    }

    private static final String REF = "OVERSEAS1:k1:e681809b5b67e9b1099bb34e8565210c9fab36a5fa3b04c252770139fbc1818b";

    @Test
    void anOverseasBeneficiaryIsBoundByItsKeyedDigestAndNeverByItsAccountIbanOrProxyValue() {
        var swift = order(Map.of("kind", "OVERSEAS", "creditorRef", REF, "beneficiary",
                Map.of("name", "J*** R**", "iban", "***6819", "ibanKey", "blind-index", "accountNumber", "***9012")));
        assertThat(SignBinding.creditorRef(swift)).isEqualTo(REF);
        assertThat(SignBinding.of(swift).get("creditorRef")).isEqualTo(REF).doesNotContain("6819", "blind-index");
        assertThat(SignBinding.bindingKid(swift)).contains("k1");
        var payNow = order(Map.of("kind", "OVERSEAS", "creditorRef", REF, "beneficiary",
                Map.of("name", "P*** N***", "proxy", Map.of("method", "UPI", "value", "p*****@okhdfc"))));
        assertThat(SignBinding.creditorRef(payNow)).isEqualTo(REF).doesNotContain("UPI", "okhdfc");
    }

    @Test
    void anOverseasOrderWithNoDigestHasNoBindingAndNeverFallsBackToTheAccount() {
        var none = order(Map.of("kind", "OVERSEAS", "beneficiary", Map.of("name", "J*** R**", "iban", "GB29NWBK60161331926819", "accountNumber", "123456789012")));
        assertThat(SignBinding.creditorRef(none)).isEmpty();
        assertThat(SignBinding.bindingKid(none)).isEmpty();
        assertThat(SignBinding.bindingKid(order(Map.of("kind", "OVERSEAS", "creditorRef", "OVERSEAS:" + "a".repeat(64))))).as("a version 0 reference").isEmpty();
        assertThat(SignBinding.bindingKid(order(Map.of("kind", "ACCOUNT", "accountNumber", "100-300001-1")))).isEmpty();
    }

    @Test
    void theIamKeyFitsSixtyFourCharactersAndDiffersPerSignCall() {
        String k1 = SignBinding.consumeKey("bank-a", "pmt_01JD00000000000000000000S1", "s-1");
        assertThat(k1).hasSizeLessThanOrEqualTo(64).isEqualTo(SignBinding.consumeKey("bank-a", "pmt_01JD00000000000000000000S1", "s-1"));
        assertThat(k1).isNotEqualTo(SignBinding.consumeKey("bank-a", "pmt_01JD00000000000000000000S1", "s-2"))
                .isNotEqualTo(SignBinding.consumeKey("bank-a", "pmt_01JD00000000000000000000S2", "s-1"));
    }
}
