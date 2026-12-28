package com.horus.bap.paymentprocess.adapter.out.process;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

import com.horus.bap.commons.money.Money;
import com.horus.bap.paymentprocess.application.port.out.CustomerGateway;
import com.horus.bap.paymentprocess.application.port.out.CustomerGateway.PayeeFacts;
import com.horus.bap.paymentprocess.application.port.out.DownstreamUnavailableException;
import com.horus.bap.paymentprocess.application.port.out.PaymentsGateway;
import com.horus.bap.paymentprocess.domain.model.CreditorKind;
import com.horus.bap.paymentprocess.domain.model.PaymentCase;
import com.horus.bap.paymentprocess.domain.model.PaymentTypeCatalog;
import com.horus.bap.paymentprocess.domain.model.ScheduleSpec;
import java.time.Instant;
import java.time.LocalDate;
import java.util.List;
import java.util.Map;
import java.util.Optional;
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
            c -> !CONFIRMED.equals(c.payeeId()));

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
        PaymentCase later = account(null).withAttrs(new ScheduleSpec(null, null, null, null, null, null, "sin_1", 2).toAttrs());
        assertThat(payeeNew(later)).isEqualTo(false);
        assertThat(launcher.variables(later, null).get("ahead")).isEqualTo(Map.of("outcome", "APPROVED", "reasonCode", ""));
        // The first payment of a plan and a payment for a later date have no approval yet: they are asked when they are made.
        PaymentCase dated = account(null).withAttrs(new ScheduleSpec(LocalDate.of(2027, 1, 4), null, null, null, null, null, null, null).toAttrs());
        assertThat(payeeNew(dated)).isEqualTo(true);
        assertThat(launcher.variables(dated, null).get("ahead")).isEqualTo(Map.of("outcome", "", "reasonCode", ""));
    }

    @Test
    void aPaymentTypeTheCatalogueDoesNotKnowIsNew() {
        assertThat(payeeNew(PaymentCase.open("bank-a", "pmt_1", "C-1001", "SOMETHING_ELSE", "100-200001-1", "100-300001-1", ONE_CENT, null,
                null, "uetr-1", NOW))).isEqualTo(true);
    }

    private static boolean readAsNew(PayeeFacts saved, PaymentCase payment) {
        CustomerGateway customers = mock(CustomerGateway.class);
        PaymentsGateway payments = mock(PaymentsGateway.class);
        when(customers.payeeFacts("bank-a", "C-1001", CONFIRMED)).thenReturn(Optional.of(saved));
        when(payments.proxyPayee("bank-a", "pxl_1")).thenReturn(Optional.of(
                new PaymentsGateway.ProxyPayee("pxl_1", "bank-a", "C-1001", "CONFIRMED", "MOBILE", "+6591234567", null)));
        when(payments.proxyPayee("bank-a", "pxl_other")).thenReturn(Optional.of(
                new PaymentsGateway.ProxyPayee("pxl_other", "bank-a", "C-1002", "CONFIRMED", "MOBILE", "+6591234567", null)));
        when(payments.proxyPayee("bank-a", "pxl_down")).thenThrow(new DownstreamUnavailableException("payments is down", null));
        return EngineProcessLauncher.payeeNewness(customers, payments).isNew(payment);
    }

    private static PayeeFacts savedAccount(String account, String bank) {
        return new PayeeFacts(CONFIRMED, "C-1001", false, account, bank, null);
    }

    private static PayeeFacts savedNumber(String value) {
        return new PayeeFacts(CONFIRMED, "C-1001", false, null, null, value);
    }

    /** The payment of {@link #account} goes to 0123456789 at DBS. */
    @Test
    void aConfirmedPayeeIsKnownOnlyForItsOwnAccount() {
        assertThat(readAsNew(savedAccount("0123456789", "DBSSSGSG"), account(CONFIRMED))).isFalse();
        assertThat(readAsNew(savedAccount("0123456789", "dbsssgsg"), account(CONFIRMED))).isFalse();
        assertThat(readAsNew(savedAccount("9876543210", "DBSSSGSG"), account(CONFIRMED))).isTrue();
        assertThat(readAsNew(savedAccount("0123456789", "OCBCSGSG"), account(CONFIRMED))).isTrue();
        assertThat(readAsNew(savedAccount("0123456789", null), account(CONFIRMED))).isTrue();
        assertThat(readAsNew(savedAccount(null, null), account(CONFIRMED))).isTrue();
        assertThat(readAsNew(savedNumber("0123456789"), account(CONFIRMED))).isTrue();
        assertThat(readAsNew(new PayeeFacts(CONFIRMED, "C-1002", false, "0123456789", "DBSSSGSG", null), account(CONFIRMED))).isTrue();
        assertThat(readAsNew(new PayeeFacts(CONFIRMED, "C-1001", true, "0123456789", "DBSSSGSG", null), account(CONFIRMED))).isTrue();
    }

    /** The name check {@code pxl_1} was made for +65 9123 4567. */
    @Test
    void aConfirmedPayNowPayeeIsKnownOnlyForTheNumberTheNameCheckWasMadeFor() {
        assertThat(readAsNew(savedNumber("+6591234567"), payNow(null, CONFIRMED))).isFalse();
        assertThat(readAsNew(savedNumber("+6598765432"), payNow(null, CONFIRMED))).isTrue();
        assertThat(readAsNew(savedAccount("0123456789", "DBSSSGSG"), payNow(null, CONFIRMED))).isTrue();
        assertThat(readAsNew(savedNumber("+6591234567"), payNow("qr_1", CONFIRMED))).isTrue();
        for (String lookup : List.of("pxl_other", "pxl_down", "pxl_unknown")) {
            assertThat(readAsNew(savedNumber("+6591234567"), PaymentCase.openProxy("bank-a", "pmt_1", "C-1001", "SG_P2P", "100-200001-1",
                    lookup, null, CONFIRMED, ONE_CENT, null, null, "uetr-1", NOW))).as(lookup).isTrue();
        }
    }
}
