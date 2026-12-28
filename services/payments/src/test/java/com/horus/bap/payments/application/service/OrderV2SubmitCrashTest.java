package com.horus.bap.payments.application.service;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import com.horus.bap.commons.money.Money;
import com.horus.bap.commons.web.ProblemException;
import com.horus.bap.payments.application.port.out.CoreHolds;
import com.horus.bap.payments.application.port.out.EventPublisher;
import com.horus.bap.payments.application.port.out.OrderV2Store;
import com.horus.bap.payments.application.port.out.PaymentHub;
import com.horus.bap.payments.application.port.out.Transactions;
import com.horus.bap.payments.domain.model.PaymentOrder;
import com.horus.bap.payments.domain.model.v2.HubStatus;
import com.horus.bap.payments.domain.model.v2.HubUpdate;
import com.horus.bap.payments.domain.model.v2.OrderStateV2;
import com.horus.bap.payments.domain.model.v2.PaymentOrderV2;
import com.horus.bap.payments.domain.model.v2.SubmissionV2;
import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.time.LocalDate;
import java.time.ZoneId;
import java.time.ZoneOffset;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import java.util.function.Supplier;
import org.junit.jupiter.api.Test;

/**
 * The service stops between claiming the single submission and calling the hub (D-082). The claim has committed, the hub
 * never answered. The same key must answer with the order as it is, and the outcome must be found by a status query; the
 * hub is never asked to submit a second time.
 */
class OrderV2SubmitCrashTest {

    static final String TENANT = "bank-a";
    static final String P1 = "pmt_01JD00000000000000000000C1";
    static final String LIM = "lim_01JD00000000000000000000C1";
    static final String E2E = "E2E01JD00000000000000000000C1";
    static final Instant T0 = Instant.parse("2026-12-09T02:00:00Z");

    final InMemoryOrders store = new InMemoryOrders();
    final ScriptedHub hub = new ScriptedHub();
    final RecordingLimits limits = new RecordingLimits();
    final Transactions tx = new Transactions() {
        @Override
        public <T> T inTransaction(Supplier<T> work) {
            return work.get();
        }
    };
    final OrderV2Policy policy = new OrderV2Policy(Map.of("OWN_TRANSFER", "INSTANT"), Set.of(),
            Map.of("INSTANT", Duration.ofSeconds(30)), Duration.ofMinutes(15), Duration.ofSeconds(60), false,
            Duration.ofHours(2), Duration.ofMinutes(1));
    final OrderV2Service service = new OrderV2Service(store, new NoEvents(), hub, new NoHolds(), limits, tx, policy,
            Clock.fixed(T0, ZoneOffset.UTC), ZoneId.of("Asia/Singapore"), (t, c, k, token, a, b) -> {
                throw new AssertionError("the submit path never spends a step-up");
            }, "PAYMENT_ORDER_SIGN");

    /** Tan Wei Ming's SGD 250.00 own transfer, authorised against limit reservation LIM. */
    PaymentOrderV2 authorised() {
        PaymentOrderV2 o = PaymentOrderV2.create(TENANT, P1, "OWN_TRANSFER", "C-1001", null, "100-200001-1",
                Money.ofMinor("SGD", 25_000), Map.of("kind", "ACCOUNT", "accountNumber", "0123456789"), "Savings to current",
                null, "7c9e6679-7425-40de-944b-e07fc1f90ae7", E2E, null, LocalDate.of(2026, 12, 9), T0);
        o = o.validated("T** W** M***", T0).order();
        return o.authorised(LIM, null, T0).order();
    }

    @Test
    void crashAfterTheClaimReplaysOnTheSameKeyAndIsResolvedByQueryNotBySecondSubmit() {
        store.insert(authorised(), "Tan Wei Ming");
        hub.crashOnSubmit = true;

        // When the process dies after the claim committed and before the hub answered
        assertThatThrownBy(() -> service.submitToHub(TENANT, P1, "s1", "corr-1")).hasMessageContaining("process stopped");

        // Then the claim is on record, and the limit reservation was pinned with it
        PaymentOrderV2 afterCrash = store.find(TENANT, P1).orElseThrow();
        assertThat(afterCrash.status()).isEqualTo(OrderStateV2.AUTHORISED);
        assertThat(afterCrash.submission().state()).isEqualTo(SubmissionV2.State.SUBMITTED);
        assertThat(limits.calls).containsExactly("pin " + LIM);

        // When the process layer repeats the call with the same key after the restart
        hub.crashOnSubmit = false;
        var replay = service.submitToHub(TENANT, P1, "s1", "corr-1");

        // Then it answers with the order as it is, without calling the hub again
        assertThat(replay.order().submission().state()).isEqualTo(SubmissionV2.State.SUBMITTED);
        assertThat(hub.submits).isEqualTo(1);

        // And another key is refused: the order was handed to the hub once
        assertThatThrownBy(() -> service.submitToHub(TENANT, P1, "s2", "corr-1"))
                .isInstanceOfSatisfying(ProblemException.class, e -> assertThat(e.code()).isEqualTo("PAYMENT_ALREADY_SUBMITTED"));

        // When the wait queries the hub, which settled it
        hub.status = new HubUpdate(HubStatus.ACSC, "HUB-77", null, null, T0.plusSeconds(4), 3L, null);
        var settled = service.queryHubStatus(TENANT, P1, "corr-1");

        // Then the order settles, the reservation is consumed, and submit was still called once only
        assertThat(settled.order().status()).isEqualTo(OrderStateV2.SETTLED);
        assertThat(hub.submits).isEqualTo(1);
        assertThat(hub.queries).isEqualTo(1);
        assertThat(limits.calls).containsExactly("pin " + LIM, "consume " + LIM);
    }

    // ---- fakes ------------------------------------------------------------------------------------------------------

    static final class ScriptedHub implements PaymentHub {
        boolean crashOnSubmit;
        HubUpdate status;
        int submits;
        int queries;

        @Override
        public SubmitOutcome submit(String tenantId, Instruction instruction) {
            submits++;
            if (crashOnSubmit) {
                throw new IllegalStateException("process stopped before the hub answered");
            }
            throw new AssertionError("a claimed order must never be submitted again");
        }

        @Override
        public ProxyAnswer lookupProxy(String tenantId, String proxyType, String proxyValue) {
            throw new AssertionError("an account order never looks up a proxy");
        }

        @Override
        public StatusAnswer status(String tenantId, String endToEndId) {
            queries++;
            return new StatusAnswer(status, true, true);
        }
    }

    static final class RecordingLimits implements OrderLimits {
        final List<String> calls = new ArrayList<>();

        @Override
        public void pinForSubmission(String tenantId, String reservationId, String paymentId) {
            calls.add("pin " + reservationId);
        }

        @Override
        public void consumeOnSettlement(String tenantId, String reservationId, String paymentId, String correlationId) {
            calls.add("consume " + reservationId);
        }

        @Override
        public void releaseOnFailure(String tenantId, String reservationId, String paymentId, String correlationId) {
            calls.add("release " + reservationId);
        }
    }

    static final class InMemoryOrders implements OrderV2Store {
        final Map<String, PaymentOrderV2> rows = new HashMap<>();
        final Map<String, String> names = new HashMap<>();

        @Override
        public List<PaymentOrderV2> findAll(String tenantId, List<String> paymentIds) {
            throw new UnsupportedOperationException();
        }

        @Override
        public java.util.Map<String, PayeeName> payeeNames(String tenantId, List<String> paymentIds) {
            throw new UnsupportedOperationException();
        }

        @Override
        public void insert(PaymentOrderV2 order, String debtorName) {
            rows.put(order.tenantId() + "/" + order.paymentId(), order);
            names.put(order.tenantId() + "/" + order.paymentId(), debtorName);
        }

        @Override
        public void auditStepUpSpentUnsigned(String tenantId, String auditId, String paymentId, String partyId, String authorisationRef,
                                             String cause, Instant at) {
        }

        @Override
        public Optional<PaymentOrderV2> find(String tenantId, String paymentId) {
            return Optional.ofNullable(rows.get(tenantId + "/" + paymentId));
        }

        @Override
        public boolean proxyLookupUsed(String tenantId, String proxyLookupId) {
            return rows.values().stream().anyMatch(o -> o.tenantId().equals(tenantId) && "PROXY".equals(o.creditorKind())
                    && proxyLookupId.equals(o.creditorField("proxyLookupId")));
        }

        @Override
        public Optional<PaymentOrderV2> findForUpdate(String tenantId, String paymentId) {
            return find(tenantId, paymentId);
        }

        @Override
        public void updateAmount(PaymentOrderV2 order) {
            update(order);
        }

        @Override
        public void update(PaymentOrderV2 order) {
            rows.put(order.tenantId() + "/" + order.paymentId(), order);
        }

        @Override
        public Optional<String> debtorName(String tenantId, String paymentId) {
            return Optional.ofNullable(names.get(tenantId + "/" + paymentId));
        }

        @Override
        public List<PaymentOrderV2> page(String tenantId, String partyId, List<OrderStateV2> states, String afterCursor, int limit) {
            return List.of();
        }

        @Override
        public List<PaymentOrderV2> pageScheduledOneOffs(String tenantId, String partyId, String afterCursor, int limit) {
            return List.of();
        }

        @Override
        public Money liveTotal(String tenantId, String partyId, String paymentType, LocalDate businessDate, String currency) {
            return Money.ofMinor(currency, 25_000);
        }

        @Override
        public List<PaymentOrderV2> claimScheduledDue(LocalDate today, int limit) {
            return List.of();
        }

        @Override
        public List<PaymentOrderV2> claimHoldsToRelease(int limit, Instant now, Instant leaseUntil) {
            return List.of();
        }

        @Override
        public boolean firstSeenHubEvent(String tenantId, String eventId, String eventType, String paymentId) {
            return true;
        }

        @Override
        public boolean firstUseOfStepUp(String tenantId, String authorisationRef, String paymentId, Instant usedAt) {
            return true;
        }
    }

    static final class NoEvents implements EventPublisher {
        @Override
        public void orderChanged(String type, PaymentOrder order, String correlationId) {
        }

        @Override
        public void orderV2Changed(String type, PaymentOrderV2 order, OrderStateV2 previous, String correlationId) {
        }

        @Override
        public void controlChanged(String type, String tenantId, String subjectId, String correlationId, Map<String, Object> data) {
        }

        @Override
        public void limitChanged(String type, String tenantId, String subjectId, String correlationId, Map<String, Object> data) {
        }
    }

    static final class NoHolds implements CoreHolds {
        @Override
        public PlaceOutcome place(String tenantId, String paymentId, String accountId, Money amount, Instant expiresAt) {
            throw new AssertionError("pattern A: no channel hold");
        }

        @Override
        public void release(String tenantId, String holdId, String paymentId) {
            throw new AssertionError("pattern A: no channel hold");
        }
    }
}
