package com.horus.bap.paymentprocess.application.service;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import com.horus.bap.commons.money.Money;
import com.horus.bap.paymentprocess.application.port.in.PaymentUseCase;
import com.horus.bap.paymentprocess.application.port.in.PaymentUseCase.StartPayment;
import com.horus.bap.paymentprocess.application.port.out.OccurrenceStarts;
import com.horus.bap.paymentprocess.application.port.out.StandingInstructions.Instruction;
import com.horus.bap.paymentprocess.domain.model.PaymentCase;
import java.util.ArrayList;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import org.junit.jupiter.api.Test;
import tools.jackson.databind.json.JsonMapper;

/**
 * #312: Satish's S$500.00 rent to Tan Mei Ling on the first of each month. When payments says occurrence 3 is due the process starts one
 * payment case for it, whatever number of times Kafka delivers the event, and never for a plan that was stopped.
 */
class OccurrenceStarterTest {

    static final String EVENT = "{\"specversion\":\"1.0\",\"id\":\"e1\",\"type\":\"payments.standing-instruction.occurrence-due.v1\","
            + "\"tenantid\":\"bank-a\",\"data\":{\"instructionId\":\"sti_01JD0000000000000000000001\",\"partyId\":\"C-1001\",\"occurrence\":3}}";

    final List<StartPayment> started = new ArrayList<>();
    final Set<String> claimed = new HashSet<>();
    Instruction instruction = rent("ACTIVE");
    boolean startFails;

    static Instruction rent(String status) {
        return new Instruction("sti_01JD0000000000000000000001", "C-1001", "SG_FAST_ACCOUNT", status, "100-200001-1",
                Money.ofMinor("SGD", 50_000),
                Map.of("kind", "ACCOUNT", "accountNumber", "0123456789", "bankCode", "DBSSSGSG", "name", "Tan Mei Ling"), "Rent");
    }

    OccurrenceStarts marks = new OccurrenceStarts() {
        @Override
        public boolean claim(String tenantId, String instructionId, int occurrence) {
            return claimed.add(tenantId + instructionId + occurrence);
        }

        @Override
        public void started(String tenantId, String instructionId, int occurrence, String paymentId) {
        }

        @Override
        public void release(String tenantId, String instructionId, int occurrence) {
            claimed.remove(tenantId + instructionId + occurrence);
        }
    };

    PaymentUseCase payments = new PaymentUseCase() {
        @Override
        public PaymentCase start(StartPayment command) {
            if (startFails) {
                throw new IllegalStateException("down");
            }
            started.add(command);
            return PaymentCase.open(command.tenantId(), "pmt_01JD00000000000000000000A1", command.customerId(), command.paymentType(),
                    command.debtorAccountId(), "100-200002-9", command.amount(), null, null, "u", java.time.Instant.EPOCH);
        }

        @Override
        public PaymentCase get(String tenantId, String customerId, String paymentId) {
            throw new UnsupportedOperationException();
        }
    };

    OccurrenceStarter starter() {
        return new OccurrenceStarter((t, i, p) -> Optional.of(instruction), marks, payments, JsonMapper.builder().build(), "MOBILE");
    }

    @Test
    void occurrenceThreeStartsOnePaymentOfTheStoredAmountToTheStoredCreditor() {
        assertThat(starter().handleMessage(EVENT)).isEqualTo(OccurrenceStarter.Result.STARTED);

        StartPayment s = started.getFirst();
        assertThat(s.amount()).isEqualTo(Money.ofMinor("SGD", 50_000));
        assertThat(s.creditorAccount().accountNumber()).isEqualTo("0123456789");
        assertThat(s.creditorAccount().bankCode()).isEqualTo("DBSSSGSG");
        assertThat(s.schedule().standingInstructionId()).isEqualTo("sti_01JD0000000000000000000001");
        assertThat(s.schedule().occurrence()).isEqualTo(3);
        assertThat(s.schedule().executionDate()).isNull();
        assertThat(s.channel()).isEqualTo("MOBILE");
    }

    @Test
    void theSameEventDeliveredAgainStartsNoSecondPayment() {
        var starter = starter();
        starter.handleMessage(EVENT);
        assertThat(starter.handleMessage(EVENT)).isEqualTo(OccurrenceStarter.Result.DUPLICATE);
        assertThat(started).hasSize(1);
    }

    @Test
    void aStoppedPlanStartsNothing() {
        instruction = rent("STOPPED");
        assertThat(starter().handleMessage(EVENT)).isEqualTo(OccurrenceStarter.Result.SKIPPED);
        assertThat(started).isEmpty();
    }

    @Test
    void aFailedStartGivesTheOccurrenceBackSoTheEventCanBeTriedAgain() {
        startFails = true;
        assertThatThrownBy(() -> starter().handleMessage(EVENT)).isInstanceOf(IllegalStateException.class);
        startFails = false;
        assertThat(starter().handleMessage(EVENT)).isEqualTo(OccurrenceStarter.Result.STARTED);
    }

    @Test
    void aProxyPlanIsNeverStartedBecauseItsNameCheckExpires() {
        instruction = new Instruction("sti_01JD0000000000000000000001", "C-1001", "SG_P2P", "ACTIVE", "100-200001-1",
                Money.ofMinor("SGD", 1_000), Map.of("kind", "PROXY", "proxyLookupId", "lk_1"), null);
        assertThat(starter().handleMessage(EVENT)).isEqualTo(OccurrenceStarter.Result.SKIPPED);
        assertThat(started).isEmpty();
    }
}
