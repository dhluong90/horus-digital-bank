package com.horus.bap.paymentprocess.application.service;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import com.horus.bap.commons.money.Money;
import com.horus.bap.paymentprocess.application.port.in.PaymentUseCase;
import com.horus.bap.paymentprocess.application.port.in.PaymentUseCase.StartPayment;
import com.horus.bap.paymentprocess.application.port.out.OccurrenceStarts;
import com.horus.bap.paymentprocess.application.port.out.StandingInstructions.Instruction;
import com.horus.bap.paymentprocess.application.port.out.StandingInstructions.LastDue;
import com.horus.bap.paymentprocess.domain.model.PaymentCase;
import java.time.LocalDate;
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

    static final LastDue DUE = new LastDue(3, LocalDate.parse("2027-03-01"), true);

    final List<StartPayment> started = new ArrayList<>();
    final Set<String> claimed = new HashSet<>();
    Instruction instruction = rent("ACTIVE");
    boolean startFails;
    RuntimeException answer;
    String refusal;
    boolean paymentsDown;
    PaymentCase stored;
    final List<String> counted = new ArrayList<>();

    static Instruction rent(String status) {
        return new Instruction("sti_01JD0000000000000000000001", "C-1001", "SG_FAST_ACCOUNT", status, "100-200001-1",
                Money.ofMinor("SGD", 50_000),
                Map.of("kind", "ACCOUNT", "accountNumber", "0123456789", "bankCode", "DBSSSGSG", "name", "Tan Mei Ling"), "Rent", DUE);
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

        @Override
        public Map<String, Integer> unstarted() {
            throw new UnsupportedOperationException();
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
            if (answer != null) {
                throw answer;
            }
            if (refusal != null) {
                throw new PaymentFailure(refusal, "refused");
            }
            started.add(command);
            return PaymentCase.open(command.tenantId(), "pmt_01JD00000000000000000000A1", command.customerId(), command.paymentType(),
                    command.debtorAccountId(), "100-200002-9", command.amount(), null, null, "u", java.time.Instant.EPOCH);
        }

        @Override
        public PaymentCase get(String tenantId, String customerId, String paymentId) {
            if (stored == null) {
                throw new CaseNotFound(paymentId);
            }
            return stored;
        }
    };

    OccurrenceStarter starter() {
        return new OccurrenceStarter(new com.horus.bap.paymentprocess.application.port.out.StandingInstructions() {
            @Override
            public Optional<Instruction> find(String t, String i, String p, int o) {
                return Optional.of(instruction);
            }

            @Override
            public Optional<String> billReference(String t, String i, String p) {
                references.incrementAndGet();
                return Optional.ofNullable(billReference);
            }

            @Override
            public void reportMissed(String t, String i, String p, int occurrence, String reason) {
                if (paymentsDown) {
                    throw new IllegalStateException("payments is down");
                }
                missed.add(occurrence + ":" + reason);
            }
        }, marks, payments, payments::start, JsonMapper.builder().build(), "MOBILE", java.time.Duration.ofMinutes(2), counted::add);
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
        assertThat(s.schedule().executionDate()).hasToString("2027-03-01");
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
                null, DUE);
        assertThat(starter().handleMessage(EVENT)).isEqualTo(OccurrenceStarter.Result.STARTED);
        assertThat(started.getFirst().billReference()).isEqualTo("4111111111111111");
        assertThat(references).hasValue(1);
    }

    @Test
    void aBillPlanStoppedWhileWaitingIsReportedNotPaidWithAMaskedReference() {
        instruction = new Instruction("sti_01JD0000000000000000000001", "C-1001", "SG_BILL", "ACTIVE", "100-200001-1",
                Money.ofMinor("SGD", 12_000), Map.of("kind", "BILLER", "billerCode", "SP_UTILITIES"), null, DUE);
        billReference = null;
        assertThat(starter().handleMessage(EVENT)).isEqualTo(OccurrenceStarter.Result.SKIPPED);
        assertThat(started).isEmpty();
        assertThat(missed).containsExactly("3:PLAN_STOPPED");
    }

    @Test
    void aProxyPlanIsNeverStartedBecauseItsNameCheckExpires() {
        instruction = new Instruction("sti_01JD0000000000000000000001", "C-1001", "SG_P2P", "ACTIVE", "100-200001-1",
                Money.ofMinor("SGD", 1_000), Map.of("kind", "PROXY", "proxyLookupId", "lk_1"), null, DUE);
        assertThat(starter().handleMessage(EVENT)).isEqualTo(OccurrenceStarter.Result.SKIPPED);
        assertThat(started).isEmpty();
    }

    // ---- #732 ---------------------------------------------------------------------------------------------------------

    private void isReportedOnceAndNotTriedAgain(String reason) {
        var starter = starter();
        assertThat(starter.handleMessage(EVENT)).isEqualTo(OccurrenceStarter.Result.SKIPPED);
        now += java.time.Duration.ofMinutes(3).toMillis();
        assertThat(starter.recover(10)).isZero();
        assertThat(started).isEmpty();
        assertThat(missed).containsExactly("3:" + reason);
        assertThat(counted).containsExactly(reason);
    }

    @Test
    void aStartTheBankRefusesForGoodIsReportedAsMissedAndNotTriedForEver() {
        refusal = "ACCOUNT_NOT_OWNED";
        isReportedOnceAndNotTriedAgain("ACCOUNT_NOT_OWNED");
    }

    private static org.springframework.web.client.RestClientResponseException answered(int status, String body) {
        return new org.springframework.web.client.RestClientResponseException("answer", org.springframework.http.HttpStatusCode.valueOf(status),
                "", org.springframework.http.HttpHeaders.EMPTY, body.getBytes(java.nio.charset.StandardCharsets.UTF_8),
                java.nio.charset.StandardCharsets.UTF_8);
    }

    private static com.horus.bap.paymentprocess.application.port.out.DownstreamUnavailableException noAnswer(String message) {
        return new com.horus.bap.paymentprocess.application.port.out.DownstreamUnavailableException(message, null);
    }

    /** Definite: every refusal the start makes, also with a code that comes later. */
    @org.junit.jupiter.params.ParameterizedTest
    @org.junit.jupiter.params.provider.MethodSource
    void aDefiniteRefusalEndsTheDateAtOnce(RuntimeException refused, String reason) {
        answer = refused;
        isReportedOnceAndNotTriedAgain(reason);
    }

    static java.util.stream.Stream<org.junit.jupiter.params.provider.Arguments> aDefiniteRefusalEndsTheDateAtOnce() {
        return java.util.stream.Stream.of(
                org.junit.jupiter.params.provider.Arguments.of(new PaymentFailure("PAYMENT_TYPE_INACTIVE", "x"), "PAYMENT_TYPE_INACTIVE"),
                org.junit.jupiter.params.provider.Arguments.of(new PaymentFailure("CREDITOR_ACCOUNT_INVALID", "x"), "CREDITOR_ACCOUNT_INVALID"),
                org.junit.jupiter.params.provider.Arguments.of(new PaymentFailure("A_CODE_OF_NEXT_YEAR", "x"), "A_CODE_OF_NEXT_YEAR"));
    }

    private static RuntimeException noBody(int status) {
        return answered(status, "");
    }

    /** Temporary: no answer, a server fault, too many calls, or this service not let in. The sweep pays it once that has passed. */
    @org.junit.jupiter.params.ParameterizedTest
    @org.junit.jupiter.params.provider.MethodSource
    void aTemporaryFailureIsTriedAgainAndNothingIsReported(RuntimeException failure) {
        answer = failure;
        var starter = starter();
        assertThatThrownBy(() -> starter.handleMessage(EVENT)).isSameAs(failure);
        now += java.time.Duration.ofMinutes(3).toMillis();
        assertThat(starter.recover(10)).isZero();
        assertThat(missed).isEmpty();
        assertThat(counted).isEmpty();
        answer = null;
        now += java.time.Duration.ofMinutes(3).toMillis();
        assertThat(starter.recover(10)).isEqualTo(1);
        assertThat(started).hasSize(1);
    }

    static java.util.stream.Stream<RuntimeException> aTemporaryFailureIsTriedAgainAndNothingIsReported() {
        return java.util.stream.Stream.of(noAnswer("payments did not answer"), noAnswer("payments answered 503"), noBody(429), noBody(408),
                noBody(401), noBody(403), noBody(500));
    }

    @Test
    void aPaymentPastTheCatchUpWindowOfPaymentsIsReportedAsMissedNeverPaidLate() {
        instruction = with(new LastDue(3, LocalDate.parse("2027-03-01"), false));
        isReportedOnceAndNotTriedAgain("START_PAST_CATCH_UP");
    }

    /** D-122: the customer approves a plan once. Nobody is there to confirm on the day, so a plan that was never approved pays nothing. */
    @Test
    void aPaymentOfAPlanTheCustomerNeverConfirmedIsReportedAsMissedAndNotStarted() {
        instruction = with(new LastDue(3, LocalDate.parse("2027-03-01"), true, true));
        isReportedOnceAndNotTriedAgain("APPROVAL_MISSING");
    }

    /** An older payments does not name the date, or names it for the payment announced last: nothing is reported, the sweep asks again. */
    @org.junit.jupiter.params.ParameterizedTest
    @org.junit.jupiter.params.provider.ValueSource(booleans = {false, true})
    void withoutItsDateFromPaymentsNothingIsStartedOrReportedAndItIsTriedAgain(boolean namesAnother) {
        instruction = with(namesAnother ? new LastDue(4, LocalDate.parse("2027-04-01"), true) : null);
        var starter = starter();
        assertThatThrownBy(() -> starter.handleMessage(EVENT)).isInstanceOf(IllegalStateException.class);
        assertThat(missed).isEmpty();
        instruction = with(DUE);
        now += java.time.Duration.ofMinutes(3).toMillis();
        assertThat(starter.recover(10)).isEqualTo(1);
        assertThat(started).hasSize(1);
    }

    @Test
    void aReportThatDoesNotReachPaymentsIsMadeAgain() {
        instruction = rent("STOPPED");
        paymentsDown = true;
        var starter = starter();
        assertThatThrownBy(() -> starter.handleMessage(EVENT)).isInstanceOf(IllegalStateException.class);
        paymentsDown = false;
        now += java.time.Duration.ofMinutes(3).toMillis();
        assertThat(starter.recover(10)).isEqualTo(1);
        assertThat(missed).containsExactly("3:PLAN_STOPPED");
    }

    /** The service stopped after the case was stored and before the claim was marked; meanwhile the window closed. The case runs. */
    @Test
    void aCaseThatAlreadyRunsIsFoundAgainAndNeverReportedAsMissed() {
        stored = running(PaymentCase.open("bank-a", "pmt_01JD00000000000000000000A1", "C-1001", "SG_FAST_ACCOUNT", "100-200001-1",
                "100-200002-9", Money.ofMinor("SGD", 50_000), null, null, "u", java.time.Instant.EPOCH));
        instruction = with(new LastDue(3, LocalDate.parse("2027-03-01"), false));
        assertThat(starter().handleMessage(EVENT)).isEqualTo(OccurrenceStarter.Result.STARTED);
        assertThat(paid).containsValue("pmt_01JD00000000000000000000A1");
        assertThat(started).isEmpty();
        assertThat(missed).isEmpty();
    }

    private static Instruction with(LastDue due) {
        Instruction i = rent("ACTIVE");
        return new Instruction(i.instructionId(), i.partyId(), i.paymentType(), i.status(), i.debtorAccountId(), i.amount(), i.creditor(),
                i.remittance(), due);
    }

    private static PaymentCase running(PaymentCase c) {
        return new PaymentCase(c.tenantId(), c.paymentId(), c.customerId(), c.paymentType(), c.debtorAccountId(), c.creditorAccountId(),
                c.amount(), c.remittanceInformation(), c.endToEndId(), c.uetr(), c.status(), c.reasonCode(), c.reasonMessage(),
                c.limitDecision(), "pi_1", c.holdId(), c.journalId(), c.createdAt(), c.completedAt(), c.stage(), c.profileVersion(),
                c.attempts(), c.reservations(), c.limit(), c.reserve(), c.screen(), c.creditorBankCode(), c.creditorName(), c.payeeId(),
                c.proxyLookupId(), c.qrRef(), c.deviceId(), c.opensAt(), c.attrs());
    }
}
