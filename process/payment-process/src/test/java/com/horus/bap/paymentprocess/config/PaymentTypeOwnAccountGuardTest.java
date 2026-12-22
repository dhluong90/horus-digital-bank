package com.horus.bap.paymentprocess.config;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatCode;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import com.horus.bap.paymentprocess.config.PaymentTypeProperties.PaymentType;
import com.horus.bap.paymentprocess.domain.model.CreditorKind;
import java.util.Map;
import org.junit.jupiter.api.Test;

/** The step-up rule skips OWN_TRANSFER and SG_INTERNAL_OWN by name, so the properties refuse to boot unless both pay an own account only. */
class PaymentTypeOwnAccountGuardTest {

    @Test
    void ownTypesMappedToOwnAccountBoot() {
        assertThatCode(() -> new PaymentTypeProperties(Map.of(
                "OWN_TRANSFER", new PaymentType("OWN_ACCOUNT", CreditorKind.OWN_ACCOUNT, null),
                "SG_INTERNAL_OWN", new PaymentType("OWN_ACCOUNT", CreditorKind.OWN_ACCOUNT, null),
                "SG_FAST_ACCOUNT", new PaymentType("FAST_ACCOUNT", CreditorKind.OTHER_BANK_ACCOUNT, null)))).doesNotThrowAnyException();
    }

    @Test
    void sgInternalOwnMappedToOtherBankAccountFailsAtBoot() {
        assertThatThrownBy(() -> new PaymentTypeProperties(Map.of(
                "SG_INTERNAL_OWN", new PaymentType("FAST_ACCOUNT", CreditorKind.OTHER_BANK_ACCOUNT, null))))
                .isInstanceOf(IllegalStateException.class)
                .hasMessageContaining("SG_INTERNAL_OWN")
                .hasMessageContaining("OWN_ACCOUNT");
    }

    @Test
    void ownTransferMappedToProxyFailsAtBoot() {
        assertThatThrownBy(() -> new PaymentTypeProperties(Map.of(
                "OWN_TRANSFER", new PaymentType("PAYNOW_MOBILE", CreditorKind.PROXY, null))))
                .isInstanceOf(IllegalStateException.class)
                .hasMessageContaining("OWN_TRANSFER");
    }

    @Test
    void shippedDefaultsAreAccepted() {
        assertThat(PaymentTypeProperties.OWN_ACCOUNT_ONLY_TYPES).containsExactlyInAnyOrder("OWN_TRANSFER", "SG_INTERNAL_OWN");
    }
}
