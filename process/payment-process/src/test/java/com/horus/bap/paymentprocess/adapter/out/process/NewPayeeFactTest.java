package com.horus.bap.paymentprocess.adapter.out.process;

import static org.assertj.core.api.Assertions.assertThat;

import com.horus.bap.commons.money.Money;
import com.horus.bap.paymentprocess.domain.model.CreditorKind;
import com.horus.bap.paymentprocess.domain.model.PaymentCase;
import com.horus.bap.paymentprocess.domain.model.PaymentTypeCatalog;
import com.horus.bap.paymentprocess.domain.model.ScheduleSpec;
import java.time.Instant;
import java.util.Map;
import org.junit.jupiter.api.Test;

/** Who counts as a new payee when a payment starts (D-122): everyone but a payee the customer saved and already confirmed a payment to. */
class NewPayeeFactTest {

    static final Instant NOW = Instant.parse("2026-12-28T02:00:00Z");
    static final Money ONE_CENT = Money.ofMinor("SGD", 1);
    static final String CONFIRMED = "pye_01JD0000000000000000000001";
    static final String SAVED_ONLY = "pye_01JD0000000000000000000002";

    final EngineProcessLauncher launcher = new EngineProcessLauncher(null, StageToggleProperties.defaults(), new PaymentTypeCatalog(Map.of(
            "INTERNAL_TRANSFER", new PaymentTypeCatalog.Settings("ON_US_ACCOUNT", CreditorKind.OWN_ACCOUNT),
            "SG_FAST_ACCOUNT", new PaymentTypeCatalog.Settings("OTHER_BANK_ACCOUNT", CreditorKind.OTHER_BANK_ACCOUNT),
            "SG_P2P", new PaymentTypeCatalog.Settings("PROXY", CreditorKind.PROXY),
            "SG_BILL", new PaymentTypeCatalog.Settings("BILLER", CreditorKind.BILLER))),
            (tenant, customer, payee) -> !CONFIRMED.equals(payee));

    private Object payeeNew(PaymentCase c) {
        return launcher.variables(c, null).get("payeeNew");
    }

    private static PaymentCase account(String payeeId) {
        return PaymentCase.open("bank-a", "pmt_1", "C-1001", "SG_FAST_ACCOUNT", "100-200001-1", "0123456789", "DBSSSGSG", "Lim Mei Ling",
                payeeId, ONE_CENT, null, null, "uetr-1", NOW);
    }

    private static PaymentCase payNow(String qrRef, String payeeId) {
        return PaymentCase.openProxy("bank-a", "pmt_1", "C-1001", "SG_P2P", "100-200001-1", "pxl_1", qrRef, payeeId, ONE_CENT, null, null,
                "uetr-1", NOW);
    }

    @Test
    void anAccountAPayNowNumberAndAQrCodeThatAreNotSavedAreNew() {
        assertThat(payeeNew(account(null))).isEqualTo(true);
        assertThat(payeeNew(account(" "))).isEqualTo(true);
        assertThat(payeeNew(payNow(null, null))).isEqualTo(true);
        assertThat(payeeNew(payNow("qr_1", null))).isEqualTo(true);
    }

    @Test
    void aSavedPayeeIsNewUntilAPaymentToItWasConfirmed() {
        assertThat(payeeNew(account(SAVED_ONLY))).isEqualTo(true);
        assertThat(payeeNew(account(CONFIRMED))).isEqualTo(false);
        assertThat(payeeNew(payNow(null, SAVED_ONLY))).isEqualTo(true);
        assertThat(payeeNew(payNow(null, CONFIRMED))).isEqualTo(false);
    }

    @Test
    void anOwnAccountAListedBillerAndALaterPaymentOfAPlanAreNot() {
        assertThat(payeeNew(PaymentCase.open("bank-a", "pmt_1", "C-1001", "INTERNAL_TRANSFER", "100-200001-1", "100-200002-1", ONE_CENT, null,
                null, "uetr-1", NOW))).isEqualTo(false);
        assertThat(payeeNew(PaymentCase.openBiller("bank-a", "pmt_1", "C-1001", "SG_BILL", "100-200001-1", "SPSERV", "8912345678", ONE_CENT,
                null, null, "uetr-1", NOW))).isEqualTo(false);
        assertThat(payeeNew(account(null).withAttrs(new ScheduleSpec(null, null, null, null, null, null, "sin_1", 2).toAttrs())))
                .isEqualTo(false);
    }

    @Test
    void aPaymentTypeTheCatalogueDoesNotKnowIsNew() {
        assertThat(payeeNew(PaymentCase.open("bank-a", "pmt_1", "C-1001", "SOMETHING_ELSE", "100-200001-1", "100-300001-1", ONE_CENT, null,
                null, "uetr-1", NOW))).isEqualTo(true);
    }
}
