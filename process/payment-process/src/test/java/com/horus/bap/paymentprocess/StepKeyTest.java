package com.horus.bap.paymentprocess;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import com.horus.bap.commons.money.Money;
import com.horus.bap.paymentprocess.adapter.in.process.OrderV2ProcessSteps;
import com.horus.bap.paymentprocess.application.port.in.OrderV2Steps;
import com.horus.bap.paymentprocess.application.port.out.OrdersV2Gateway.NewOrder;
import com.horus.bap.paymentprocess.application.port.out.OrdersV2Gateway.Order;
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
        OrderV2Steps recordingSteps = new OrderV2Steps() {
            @Override
            public Order create(String tenantId, String key, NewOrder order) {
                throw new UnsupportedOperationException();
            }

            @Override
            public Order read(String tenantId, String paymentId) {
                throw new UnsupportedOperationException();
            }

            @Override
            public Order readAgain(String tenantId, String paymentId) {
                throw new UnsupportedOperationException();
            }

            @Override
            public Order validate(String tenantId, String key, String paymentId) {
                keysSeen.add(key);
                return new Order(paymentId, "VALIDATED", false, null, null, null, null, null, null);
            }

            @Override
            public Order reject(String tenantId, String key, String paymentId, String reasonCode, String reasonMessage) {
                throw new UnsupportedOperationException();
            }

            @Override
            public boolean rejectUnlessEnded(String tenantId, String key, String paymentId, String reasonCode, String reasonMessage) {
                throw new UnsupportedOperationException();
            }

            @Override
            public Order holdForReview(String tenantId, String key, String paymentId, String reviewCaseId, boolean waitsForDecision) {
                throw new UnsupportedOperationException();
            }

            @Override
            public Order block(String tenantId, String key, String paymentId, String reasonCode, String reviewCaseId) {
                throw new UnsupportedOperationException();
            }

            @Override
            public Map<String, Object> reserveLimit(String tenantId, String key, String partyId, String paymentType, String paymentId,
                                                    Money amount, Money dailyLimit, Money perPaymentLimit, String channel) {
                throw new UnsupportedOperationException();
            }

            @Override
            public java.util.Optional<com.horus.bap.paymentprocess.domain.model.LimitPosition> limitPosition(String tenantId, String partyId,
                    String limitType, String currency, String channel) {
                throw new UnsupportedOperationException();
            }

            @Override
            public void releaseLimit(String tenantId, String key, String paymentId) {
                throw new UnsupportedOperationException();
            }

            @Override
            public Map<String, Object> authorise(String tenantId, String key, String paymentId, String limitReservationId) {
                throw new UnsupportedOperationException();
            }

            @Override
            public Order submitToHub(String tenantId, String key, String paymentId) {
                throw new UnsupportedOperationException();
            }

            @Override
            public Map<String, Object> hubWaitStart() {
                throw new UnsupportedOperationException();
            }

            @Override
            public boolean hubTickDue(String tenantId, Instant readAt, boolean pending) {
                throw new UnsupportedOperationException();
            }

            @Override
            public Map<String, Object> hubCheck(String tenantId, String paymentId, int queries, Instant waitingSince) {
                throw new UnsupportedOperationException();
            }
        };

        var adapter = OrderV2ProcessSteps.validate(recordingSteps);
        Map<String, Object> attempt1 = Map.of("paymentId", "pmt_99", "occurrence", 1);
        Map<String, Object> attempt2 = Map.of("paymentId", "pmt_99", "occurrence", 2);

        Instant deadline = Instant.parse("2026-11-28T12:00:00Z");
        adapter.execute(new AdapterCall("bank-a", "inst-1", "validate-order", "pmt_99", "job-101", "att-1", "tok-1", 1, deadline, attempt1));
        adapter.execute(new AdapterCall("bank-a", "inst-2", "validate-order", "pmt_99", "job-202", "att-2", "tok-2", 2, deadline, attempt1));
        adapter.execute(new AdapterCall("bank-a", "inst-3", "validate-order", "pmt_99", "job-303", "att-3", "tok-3", 1, deadline, attempt2));

        assertThat(keysSeen).containsExactly(
                "pmt_99:payment-order:validate:1",
                "pmt_99:payment-order:validate:1",
                "pmt_99:payment-order:validate:2");
    }
}
