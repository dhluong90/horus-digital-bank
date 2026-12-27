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

    /** Claims with the time they were taken; a claim with no payment older than the lease can be taken again. */
    final Map<String, Long> claimedAt = new java.util.HashMap<>();
    final Map<String, String> paid = new java.util.HashMap<>();
    final Map<String, String> partyOf = new java.util.HashMap<>();
    long now = 1_000;

    OccurrenceStarts marks = new OccurrenceStarts() {
        @Override
        public boolean claim(String tenantId, String instructionId, String partyId, int occurrence, java.time.Duration lease) {
            String k = tenantId + instructionId + occurrence;
            Long at = claimedAt.get(k);
            if (at != null && (paid.containsKey(k) || at > now - lease.toMillis())) {
                return false;
            }
            claimedAt.put(k, now);
            partyOf.put(k, partyId);
            claimed.add(k);
            return true;
        }

        @Override
        public void started(String tenantId, String instructionId, int occurrence, String paymentId) {
            paid.put(tenantId + instructionId + occurrence, paymentId);
        }

        @Override
        public void release(String tenantId, String instructionId, int occurrence) {
            claimedAt.remove(tenantId + instructionId + occurrence);
        }

        @Override
        public List<Claim> stale(java.time.Duration lease, int limit) {
            List<Claim> out = new ArrayList<>();
            claimedAt.forEach((k, at) -> {
                if (!paid.containsKey(k) && at <= now - lease.toMillis()) {
                    out.add(new Claim("bank-a", "sti_01JD0000000000000000000001", partyOf.get(k), 3));
                }
            });
            return out;
        }
    };

    final List<String> missed = new ArrayList<>();
    String billReference = "4111111111111111";
    java.util.concurrent.atomic.AtomicInteger references = new java.util.concurrent.atomic.AtomicInteger();

    PaymentUseCase payments = new PaymentUseCase() {
        @Override
        public Prepared prepare(StartPayment c) {
            throw new UnsupportedOperationException();
        }

        @Override
        public PaymentCase start(Prepared p) {
            throw new UnsupportedOperationException();
        }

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
        return new OccurrenceStarter(new com.horus.bap.paymentprocess.application.port.out.StandingInstructions() {
            @Override
            public Optional<Instruction> find(String t, String i, String p) {
                return Optional.of(instruction);
            }

            @Override
            public Optional<String> billReference(String t, String i, String p) {
                references.incrementAndGet();
                return Optional.ofNullable(billReference);
            }

            @Override
            public void reportMissed(String t, String i, String p, int occurrence, String reason) {
                missed.add(occurrence + ":" + reason);
            }
        }, marks, payments, JsonMapper.builder().build(), "MOBILE", java.time.Duration.ofMinutes(2));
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
    void aStartThatDiedIsTakenOverOnceTheLeaseRanOutNeverSilentlyLost() {
        var starter = starter();
        startFails = true;
        assertThatThrownBy(() -> starter.handleMessage(EVENT)).isInstanceOf(IllegalStateException.class);
        startFails = false;
        // inside the lease a redelivery is ignored, the occurrence is still claimed
        assertThat(starter.handleMessage(EVENT)).isEqualTo(OccurrenceStarter.Result.DUPLICATE);
        assertThat(starter.recover(10)).isZero();
        now += java.time.Duration.ofMinutes(3).toMillis();
        assertThat(starter.recover(10)).isEqualTo(1);
        assertThat(started).hasSize(1);
        assertThat(starter.recover(10)).isZero();
    }

    @Test
    void aLastOccurrenceOfACompletedPlanIsStillPaid() {
        instruction = rent("COMPLETED");
        assertThat(starter().handleMessage(EVENT)).isEqualTo(OccurrenceStarter.Result.STARTED);
        assertThat(started).hasSize(1);
    }

    @Test
    void aStoppedPlanTellsPaymentsTheOccurrenceWillNotRunSoTheCustomerIsTold() {
        instruction = rent("STOPPED");
        assertThat(starter().handleMessage(EVENT)).isEqualTo(OccurrenceStarter.Result.SKIPPED);
        assertThat(missed).containsExactly("3:PLAN_STOPPED");
        // the same event again does not report twice
        assertThat(starter().handleMessage(EVENT)).isEqualTo(OccurrenceStarter.Result.DUPLICATE);
        assertThat(missed).hasSize(1);
    }

    @Test
    void aBillPlanReadsTheReferenceFromPaymentsOnTheDayAndNeverFromTheEvent() {
        instruction = new Instruction("sti_01JD0000000000000000000001", "C-1001", "SG_BILL", "ACTIVE", "100-200001-1",
                Money.ofMinor("SGD", 12_000), Map.of("kind", "BILLER", "billerCode", "SP_UTILITIES", "billReference", "4111********1111"),
                null);
        assertThat(starter().handleMessage(EVENT)).isEqualTo(OccurrenceStarter.Result.STARTED);
        assertThat(started.getFirst().billReference()).isEqualTo("4111111111111111");
        assertThat(references).hasValue(1);
    }

    @Test
    void aBillPlanStoppedWhileWaitingIsReportedNotPaidWithAMaskedReference() {
        instruction = new Instruction("sti_01JD0000000000000000000001", "C-1001", "SG_BILL", "ACTIVE", "100-200001-1",
                Money.ofMinor("SGD", 12_000), Map.of("kind", "BILLER", "billerCode", "SP_UTILITIES"), null);
        billReference = null;
        assertThat(starter().handleMessage(EVENT)).isEqualTo(OccurrenceStarter.Result.SKIPPED);
        assertThat(started).isEmpty();
        assertThat(missed).containsExactly("3:PLAN_STOPPED");
    }

    @Test
    void aProxyPlanIsNeverStartedBecauseItsNameCheckExpires() {
        instruction = new Instruction("sti_01JD0000000000000000000001", "C-1001", "SG_P2P", "ACTIVE", "100-200001-1",
                Money.ofMinor("SGD", 1_000), Map.of("kind", "PROXY", "proxyLookupId", "lk_1"), null);
        assertThat(starter().handleMessage(EVENT)).isEqualTo(OccurrenceStarter.Result.SKIPPED);
        assertThat(started).isEmpty();
    }
}
