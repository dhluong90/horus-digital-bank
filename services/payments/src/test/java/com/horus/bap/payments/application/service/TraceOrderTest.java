package com.horus.bap.payments.application.service;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

import com.horus.bap.payments.application.port.in.TraceUseCase;
import com.horus.bap.payments.application.port.out.OrderV2Store;
import com.horus.bap.payments.application.port.out.TraceStore;
import com.horus.bap.payments.config.OpsProperties;
import com.horus.bap.payments.domain.model.ops.OpsActor;
import com.horus.bap.payments.domain.model.ops.OpsRole;
import java.time.Clock;
import java.time.Instant;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import org.junit.jupiter.api.Test;

/** M5 check 14 (#332): the trace shows stored times as they are and leads with the order's own creation step. */
class TraceOrderTest {

    private static final Instant EVENT_AT = Instant.parse("2026-12-22T08:01:24.447016Z");
    private static final Instant CREATED_AT = Instant.parse("2026-12-22T08:01:24.447412Z");
    private static final Instant AUDIT_AT = Instant.parse("2026-12-22T08:05:00Z");

    private static final OrderV2Store ORDERS = mock(OrderV2Store.class);
    private static final MaskedPayees PAYEES = new MaskedPayees(ORDERS);

    @Test
    void trace_names_the_payee_masked_whatever_the_order_row_holds() {
        when(ORDERS.payeeNames("t1", List.of("pmt_1"))).thenReturn(Map.of("pmt_1", new OrderV2Store.PayeeName("Goh Ah Kow", false, null)));
        TraceService service = new TraceService(new Fake(), new Direct(), null, Clock.systemUTC(), PAYEES);

        TraceUseCase.Trace trace = service.trace("t1", "pmt_1", new OpsActor("op-1", "Operator", Set.of(OpsRole.VIEWER)));

        assertThat(trace.steps().get(0).detail()).containsEntry("creditorName", "Goh A*** K***").containsEntry("debtorName", "Tan W*** M***");
    }

    @Test
    void trace_keeps_the_stored_times_and_leads_with_the_order_created_step() {
        // Given an order stored 0.4 ms after its own first event, and an audit step that is also titled "Order created"
        TraceStore store = new Fake(List.of(new TraceStore.AuditRow("OPS", "Order created", "op-9", "VIEWER", null, AUDIT_AT)));
        TraceService service = new TraceService(store, new Direct(), null, Clock.systemUTC(), PAYEES);
        OpsActor actor = new OpsActor("op-1", "Operator", Set.of(OpsRole.VIEWER));

        // When the trace is built
        TraceUseCase.Trace trace = service.trace("t1", "pmt_1", actor);

        // Then the order's own step is first with the stored createdAt, the audit step with the same title keeps its own place and time
        TraceUseCase.Step first = trace.steps().get(0);
        assertThat(first.kind()).isEqualTo("PROCESS");
        assertThat(first.at()).isEqualTo(CREATED_AT);
        assertThat(trace.steps()).extracting(TraceUseCase.Step::at).containsExactly(CREATED_AT, EVENT_AT, AUDIT_AT);
        assertThat(trace.steps().get(2).kind()).isEqualTo("AUDIT");
        assertThat(trace.steps().get(2).title()).isEqualTo("Order created");
    }

    @Test
    void trace_does_not_fail_on_a_step_without_a_time() {
        // Given an audit row with no time
        TraceStore store = new Fake(List.of(new TraceStore.AuditRow("OPS", "Note added", "op-9", "VIEWER", null, null)));
        TraceService service = new TraceService(store, new Direct(), null, Clock.systemUTC(), PAYEES);

        // When the trace is built
        TraceUseCase.Trace trace = service.trace("t1", "pmt_1", new OpsActor("op-1", "Operator", Set.of(OpsRole.VIEWER)));

        // Then the order step leads and the undated step goes last
        assertThat(trace.steps()).extracting(TraceUseCase.Step::title).containsExactly("Order created", "PaymentAccepted", "Note added");
    }

    private static final class Direct implements com.horus.bap.payments.application.port.out.Transactions {
        @Override
        public <T> T inTransaction(java.util.function.Supplier<T> work) {
            return work.get();
        }
    }

    private static final class Fake implements TraceStore {
        private final List<AuditRow> audit;

        Fake() {
            this(List.of());
        }

        Fake(List<AuditRow> audit) {
            this.audit = audit;
        }

        @Override
        public List<OrderRow> search(String t, TraceUseCase.SearchQuery q, Instant a, String i, int l) {
            return List.of();
        }

        @Override
        public Optional<OrderRow> order(String t, String id) {
            return Optional.of(new OrderRow(id, "FAST", "p1", "SETTLED", "SGD", 1000, null, null, null, null, "Tan Wei Ming", "Lim Hui Ling",
                    CREATED_AT, null, null, null, null, null));
        }

        @Override
        public List<OrderEvent> orderEvents(String t, String id) {
            return List.of(new OrderEvent("PaymentAccepted", EVENT_AT, "ACCEPTED", null, null, null, null));
        }

        @Override
        public List<HubInboxRow> hubInbox(String t, String id) {
            return List.of();
        }

        @Override
        public List<TraceUseCase.RuleDecision> decisions(String t, String id) {
            return List.of();
        }

        @Override
        public List<AuditRow> audit(String t, String id) {
            return audit;
        }

        @Override
        public boolean insertDecision(TraceUseCase.RuleDecision d, String id) {
            return true;
        }

        @Override
        public boolean orderExists(String t, String id) {
            return true;
        }

        @Override
        public void opsAudit(String t, String a, String id, String actor, String n, String r, String reason, boolean u, String f, Instant at) {
        }
    }
}
