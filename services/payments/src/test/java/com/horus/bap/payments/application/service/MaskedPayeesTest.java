package com.horus.bap.payments.application.service;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyInt;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.ArgumentMatchers.isNull;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.times;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

import com.horus.bap.commons.money.Money;
import com.horus.bap.payments.application.port.in.ActivityUseCase;
import com.horus.bap.payments.application.port.in.RecallUseCase;
import com.horus.bap.payments.application.port.out.AlertStore;
import com.horus.bap.payments.application.port.out.CoreEntries;
import com.horus.bap.payments.application.port.out.DuplicateOrderLookup;
import com.horus.bap.payments.application.port.out.M4Events;
import com.horus.bap.payments.application.port.out.OrderReferences;
import com.horus.bap.payments.application.port.out.OrderReferences.Brief;
import com.horus.bap.payments.application.port.out.OrderV2Store;
import com.horus.bap.payments.application.port.out.OrderV2Store.PayeeName;
import com.horus.bap.payments.application.port.out.RecallStore;
import com.horus.bap.payments.config.M4Properties;
import com.horus.bap.payments.domain.model.PaymentAlert;
import com.horus.bap.payments.domain.model.v2.PaymentOrderV2;
import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.time.LocalDate;
import java.time.ZoneOffset;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.mockito.ArgumentCaptor;
import org.springframework.boot.context.properties.bind.Binder;
import org.springframework.boot.context.properties.source.MapConfigurationPropertySource;

/** #723: one place says who was paid, masked, for the activity list and for the alerts. The store's part per kind is in M4ApiTest. */
class MaskedPayeesTest {

    static final String T = "bank-a";
    static final Instant NOW = Instant.parse("2026-12-28T03:00:00Z");
    static final Money AMOUNT = Money.ofMinor("SGD", 25000);

    final OrderV2Store orders = mock(OrderV2Store.class);
    final MaskedPayees payees = new MaskedPayees(orders);

    @BeforeEach
    void names() {
        Map<String, PayeeName> kept = Map.of("pmt_1", new PayeeName("Lim Mei Ling", false, null), "pmt_2", new PayeeName("SP Services", true, null),
                "pmt_3", new PayeeName(" \u3000", false, null), "pmt_6", new PayeeName("T** W** M***", false, null), "pmt_5", new PayeeName(null, false, "Kopi House Pte"));
        when(orders.payeeNames(eq(T), any())).thenAnswer(i -> {
            Map<String, PayeeName> found = new java.util.LinkedHashMap<>(kept);
            found.keySet().retainAll(i.<List<String>>getArgument(1));
            return found;
        });
    }

    @Test
    void aNameIsMaskedAndABlankOrMissingOneIsLeftOut() {
        assertThat(payees.of(T, List.of("pmt_1", "pmt_2", "pmt_3", "pmt_4"))).isEqualTo(Map.of("pmt_1", "Lim M*** L***", "pmt_2", "SP Services"));
        assertThat(payees.of(T, "pmt_1")).isEqualTo("Lim M*** L***");
        assertThat(payees.of(T, "pmt_4")).isNull();
    }

    @Test
    void theDuplicateWarningNamesABillerInFullAndAPersonMasked() {
        DuplicateOrderLookup lookup = mock(DuplicateOrderLookup.class);
        when(orders.find(eq(T), any())).thenReturn(Optional.of(mock(PaymentOrderV2.class)));
        DuplicateCheckService check = new DuplicateCheckService(orders, lookup, Clock.fixed(NOW, ZoneOffset.UTC), Duration.ofMinutes(10), payees);
        for (var e : Map.of("pmt_1", "Lim M*** L***", "pmt_2", "SP Services").entrySet()) {
            when(lookup.newestRepeat(eq(T), eq("pmt_new"), any(), any()))
                    .thenReturn(Optional.of(new DuplicateOrderLookup.Row(e.getKey(), "SG_BILL", AMOUNT, NOW)));
            assertThat(check.find(T, "pmt_new").orElseThrow().payeeNameMasked()).isEqualTo(e.getValue());
        }
    }

    @Test
    void aNameMaskedElsewhereReadsWithThreeStarsAWord() {
        assertThat(payees.of(T, "pmt_6")).isEqualTo("T*** W*** M***");
        assertThat(payees.asConfirmed(T, "pmt_6")).isEqualTo("T*** W*** M***");
    }

    @Test
    void onlyTheCustomerWhoScannedAQrReadsItsMerchantNameAsConfirmed() {
        assertThat(payees.asConfirmed(T, "pmt_5")).isEqualTo("Kopi House Pte");
        assertThat(payees.of(T, "pmt_5")).isEqualTo("Kopi H*** P***");
        assertThat(payees.asConfirmed(T, "pmt_1")).isEqualTo("Lim M*** L***");
    }

    @Test
    void theActivityListReadsEveryPayeeInOneQuery() {
        CoreEntries core = mock(CoreEntries.class);
        OrderReferences references = mock(OrderReferences.class);
        when(core.list(eq(T), eq("C-1001"), eq("acc-1"), any(), isNull(), isNull(), anyInt())).thenReturn(Optional.of(new CoreEntries.Page(
                List.of(debit("HUB-1"), debit("HUB-4"), debit("HUB-9")), null, false, null)));
        when(references.byReference(eq(T), eq("C-1001"), any())).thenReturn(Map.of("HUB-1", brief("pmt_1"), "HUB-4", brief("pmt_4")));
        when(references.inProgress(eq(T), eq("C-1001"), eq("acc-1"), anyInt())).thenReturn(List.of(brief("pmt_2")));
        ActivityUseCase.Page page = new ActivityService(core, references, orders, payees, mock(RecallStore.class), mock(RecallUseCase.class),
                Clock.fixed(NOW, ZoneOffset.UTC), ZoneOffset.UTC, new M4Properties.Activity(20, 50, 12, 5, java.util.Set.of("SCHEDULE_CANCELLED"))).activity(T, "C-1001", "acc-1", null, null);

        assertThat(page.data().get(0).payment().payeeName()).isEqualTo("Lim M*** L***");
        assertThat(page.data().get(0).counterpartyNameMasked()).isEqualTo("Lim M*** L***"); // one payee reads one way, not as the core masks it
        assertThat(page.data().get(1).payment().payeeName()).isNull();
        assertThat(page.data().get(1).counterpartyNameMasked()).isEqualTo("L*** M*** L***"); // no payee on the payment: the core's text stays
        assertThat(page.data().get(2).payment()).isNull();
        assertThat(page.inProgress()).extracting(Brief::payeeName).containsExactly("SP Services");
        verify(orders, times(1)).payeeNames(eq(T), any());
    }

    @Test
    void everyAlertAboutAPaymentNamesItsPayeeMaskedAndNeverInFull() {
        AlertStore store = mock(AlertStore.class);
        M4Events events = mock(M4Events.class);
        when(store.insert(any())).thenReturn(true);
        M4Properties.Alerts wording = new Binder(new MapConfigurationPropertySource(Map.of())).bindOrCreate("payments.alerts", M4Properties.Alerts.class);
        AlertService alerts = new AlertService(store, events, wording, payees);
        alerts.recallRequested(T, "C-1001", "rcl_1", "pmt_1", "acc-1", AMOUNT, "HUB-1", NOW, "c");
        alerts.paymentReturned(T, "C-1001", "pmt_1", "acc-1", AMOUNT, "CREDITOR_ACCOUNT_CLOSED", false, "RTN-1", NOW, "c");
        alerts.repairResolved(T, "C-1001", "rep_1", "pmt_1", "acc-1", AMOUNT, AlertService.RepairOutcome.SETTLED, NOW, "c");
        alerts.paymentReturned(T, "C-1001", "pmt_4", "acc-1", AMOUNT, null, false, "RTN-4", NOW, "c");

        ArgumentCaptor<PaymentAlert> raised = ArgumentCaptor.forClass(PaymentAlert.class);
        verify(events, times(4)).alertRaised(raised.capture(), eq("c"));
        assertThat(raised.getAllValues()).extracting(PaymentAlert::counterparty)
                .containsExactly("Lim M*** L***", "Lim M*** L***", "Lim M*** L***", null);
        assertThat(raised.getAllValues().toString()).doesNotContain("Mei Ling");
    }

    private static CoreEntries.Entry debit(String reference) {
        return new CoreEntries.Entry("ENT-" + reference, "acc-1", "DEBIT", AMOUNT, "PAYMENT", LocalDate.of(2026, 12, 28), LocalDate.of(2026, 12, 28),
                NOW, reference, null, "L*** M*** L***", null, null);
    }

    private static Brief brief(String paymentId) {
        return new Brief(paymentId, "SG_FAST_ACCOUNT", "SETTLED", null, null, null, "E2E", "acc-1", AMOUNT, NOW, NOW, "uetr", false, null);
    }
}
