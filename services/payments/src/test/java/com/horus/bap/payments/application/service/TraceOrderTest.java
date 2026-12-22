package com.horus.bap.payments.application.service;

import static org.assertj.core.api.Assertions.assertThat;

import com.horus.bap.payments.application.port.in.TraceUseCase;
import com.horus.bap.payments.application.port.out.TraceStore;
import com.horus.bap.payments.config.OpsProperties;
import com.horus.bap.payments.domain.model.ops.OpsActor;
import com.horus.bap.payments.domain.model.ops.OpsRole;
import java.time.Clock;
import java.time.Instant;
import java.util.List;
import java.util.Optional;
import java.util.Set;
import org.junit.jupiter.api.Test;

/** M5 check 14 (#332): the order row is stamped by the application clock, its events by the database, so they can disagree by a fraction of a millisecond. */
class TraceOrderTest {

    private static final Instant EVENT_AT = Instant.parse("2026-12-22T08:01:24.447016Z");
    private static final Instant CREATED_AT = Instant.parse("2026-12-22T08:01:24.447412Z");

    @Test
    void trace_is_in_time_order_when_the_order_clock_is_ahead_of_the_first_event() {
        // Given an order stamped 0.4 ms after its own first event
        TraceStore store = new Fake();
        TraceService service = new TraceService(store, new Direct(), null, Clock.systemUTC());
        OpsActor actor = new OpsActor("op-1", "Operator", Set.of(OpsRole.VIEWER));

        // When the trace is built
        TraceUseCase.Trace trace = service.trace("t1", "pmt_1", actor);

        // Then "Order created" is first and no step is earlier than the step before it
        assertThat(trace.steps().get(0).title()).isEqualTo("Order created");
        for (int i = 1; i < trace.steps().size(); i++) {
            assertThat(trace.steps().get(i).at()).isAfterOrEqualTo(trace.steps().get(i - 1).at());
        }
        assertThat(trace.steps()).extracting(TraceUseCase.Step::title).containsExactly("Order created", "PaymentAccepted");
    }

    private static final class Direct implements com.horus.bap.payments.application.port.out.Transactions {
        @Override
        public <T> T inTransaction(java.util.function.Supplier<T> work) {
            return work.get();
        }
    }

    private static final class Fake implements TraceStore {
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
            return List.of();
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
