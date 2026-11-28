package com.horus.bap.paymentprocess;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import com.horus.bap.commons.money.Money;
import com.horus.bap.paymentprocess.adapter.in.process.PaymentProcessSteps;
import com.horus.bap.paymentprocess.application.port.in.PaymentSteps;
import com.horus.bap.paymentprocess.application.port.out.LedgerGateway.HoldResult;
import com.horus.bap.paymentprocess.application.port.out.PaymentsGateway.NewOrder;
import com.horus.bap.paymentprocess.application.port.out.PaymentsGateway.Order;
import com.horus.bap.paymentprocess.domain.model.StepKey;
import io.github.dhluong90.bpm.process.spi.AdapterCall;
import java.time.Instant;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import org.junit.jupiter.api.Test;

class StepKeyTest {

    @Test
    void formatsStepKeysAndRailInstructionIdsDeterministically() {
        StepKey key1 = StepKey.of("pmt_1", "pay-funds-reservation-v1", "hold", 1);
        assertThat(key1.value()).isEqualTo("pmt_1:pay-funds-reservation-v1:hold:1");
        assertThat(key1.nextOccurrence().value()).isEqualTo("pmt_1:pay-funds-reservation-v1:hold:2");
        assertThat(StepKey.railInstructionId("uetr-abc", 1)).isEqualTo("uetr-abc-1");
        assertThat(StepKey.railInstructionId("uetr-abc", 2)).isEqualTo("uetr-abc-2");
    }

    @Test
    void rejectsBlankSegmentsColonsOrInvalidOccurrence() {
        assertThatThrownBy(() -> StepKey.of("", "sub", "step", 1)).isInstanceOf(IllegalArgumentException.class);
        assertThatThrownBy(() -> StepKey.of("pmt:1", "sub", "step", 1)).isInstanceOf(IllegalArgumentException.class);
        assertThatThrownBy(() -> StepKey.of("pmt_1", "sub", "step", 0)).isInstanceOf(IllegalArgumentException.class);
        assertThatThrownBy(() -> StepKey.railInstructionId("", 1)).isInstanceOf(IllegalArgumentException.class);
        assertThatThrownBy(() -> StepKey.railInstructionId("u", 0)).isInstanceOf(IllegalArgumentException.class);
    }

    @Test
    void replayProducesIdenticalKeysAcrossDifferentJobIdsAndNewOccurrenceGetsDifferentKey() {
        List<String> keysSeen = new ArrayList<>();
        var fake = new FakeDownstreams();
        PaymentSteps recordingSteps = new PaymentSteps() {
            @Override
            public Order createOrder(String tenantId, String key, NewOrder order) {
                keysSeen.add(key);
                return fake.createOrder(tenantId, key, order);
            }

            @Override
            public HoldResult placeHold(String tenantId, String key, String paymentId, String accountId, Money amount) {
                keysSeen.add(key);
                return fake.placeHold(tenantId, key, paymentId, accountId, amount);
            }

            @Override
            public String capture(String tenantId, String key, String holdId, String creditAccountId) {
                return fake.capture(tenantId, key, holdId, creditAccountId);
            }

            @Override
            public Order completeOrder(String tenantId, String key, String paymentId, String holdId, String journalId) {
                return fake.completeOrder(tenantId, key, paymentId, holdId, journalId);
            }

            @Override
            public Order rejectOrder(String tenantId, String key, String paymentId, String reasonCode, String reasonMessage) {
                return fake.rejectOrder(tenantId, key, paymentId, reasonCode, reasonMessage);
            }

            @Override
            public void recordLimit(String tenantId, String paymentId, String decisionId, String outcome, Money dailyLimit,
                                    Money projectedDailyTotal) {
            }

            @Override
            public void finish(String tenantId, String paymentId, String status, String reasonCode, String reasonMessage, String holdId,
                               String journalId) {
            }
        };

        var adapter = PaymentProcessSteps.placeHold(recordingSteps);
        Map<String, Object> attempt1 = Map.of(
                "paymentId", "pmt_99",
                "subprocess", "pay-funds-reservation-v1",
                "step", "hold",
                "occurrence", 1,
                "debtorAccountId", FakeDownstreams.EVERYDAY,
                "currency", "SGD",
                "amountMinor", 20_000L);
        Map<String, Object> attempt2 = Map.of(
                "paymentId", "pmt_99",
                "subprocess", "pay-funds-reservation-v1",
                "step", "hold",
                "occurrence", 2,
                "debtorAccountId", FakeDownstreams.EVERYDAY,
                "currency", "SGD",
                "amountMinor", 20_000L);

        Instant deadline = Instant.parse("2026-11-28T12:00:00Z");
        adapter.execute(new AdapterCall("bank-a", "inst-1", "hold-node", "pmt_99", "job-101", "att-1", "tok-1", 1, deadline, attempt1));
        adapter.execute(new AdapterCall("bank-a", "inst-2", "hold-node", "pmt_99", "job-202", "att-2", "tok-2", 2, deadline, attempt1));
        adapter.execute(new AdapterCall("bank-a", "inst-3", "hold-node", "pmt_99", "job-303", "att-3", "tok-3", 1, deadline, attempt2));

        assertThat(keysSeen).containsExactly(
                "pmt_99:pay-funds-reservation-v1:hold:1",
                "pmt_99:pay-funds-reservation-v1:hold:1",
                "pmt_99:pay-funds-reservation-v1:hold:2");
        assertThat(fake.calls).containsExactly("placeHold", "placeHold");
    }
}
