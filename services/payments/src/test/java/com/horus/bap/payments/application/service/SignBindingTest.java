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
        assertThat(SignBinding.creditorRef(order(Map.of("kind", "OVERSEAS", "beneficiary",
                Map.of("name", "Priya", "iban", "GB29NWBK60161331926819"))))).isEqualTo("GB29NWBK60161331926819");
        assertThat(SignBinding.creditorRef(order(Map.of("kind", "OVERSEAS", "beneficiary",
                Map.of("name", "Priya", "proxy", Map.of("method", "UPI", "value", "priya@okhdfc")))))).isEqualTo("UPI:priya@okhdfc");
    }

    @Test
    void theIamKeyFitsSixtyFourCharactersAndDiffersPerSignCall() {
        String k1 = SignBinding.consumeKey("bank-a", "pmt_01JD00000000000000000000S1", "s-1");
        assertThat(k1).hasSizeLessThanOrEqualTo(64).isEqualTo(SignBinding.consumeKey("bank-a", "pmt_01JD00000000000000000000S1", "s-1"));
        assertThat(k1).isNotEqualTo(SignBinding.consumeKey("bank-a", "pmt_01JD00000000000000000000S1", "s-2"))
                .isNotEqualTo(SignBinding.consumeKey("bank-a", "pmt_01JD00000000000000000000S2", "s-1"));
    }
}
