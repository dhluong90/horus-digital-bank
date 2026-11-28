package com.horus.bap.paymentprocess;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import io.github.dhluong90.bpm.process.api.MessageNotCorrelatedException;
import io.github.dhluong90.bpm.process.api.MessageService;
import io.github.dhluong90.bpm.process.api.MessageService.MessageDelivery;
import io.github.dhluong90.bpm.process.api.ProcessEngine;
import io.github.dhluong90.bpm.process.api.ProcessInstance;
import io.github.dhluong90.bpm.process.api.StartRequest;
import io.github.dhluong90.bpm.process.spi.AdapterCall;
import io.github.dhluong90.bpm.process.spi.AdapterResult;
import io.github.dhluong90.bpm.process.spi.HandlerResult;
import io.github.dhluong90.bpm.process.spi.ServiceAdapter;
import io.github.dhluong90.bpm.process.spi.ServiceCall;
import io.github.dhluong90.bpm.process.spi.ServiceTaskHandler;
import java.time.Duration;
import java.util.List;
import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.function.Function;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.test.context.TestConfiguration;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Lazy;
import org.springframework.context.annotation.Primary;
import org.springframework.security.core.authority.SimpleGrantedAuthority;
import org.springframework.security.core.context.SecurityContextHolder;
import org.springframework.security.oauth2.jwt.Jwt;
import org.springframework.security.oauth2.jwt.JwtDecoder;
import org.springframework.security.oauth2.server.resource.authentication.JwtAuthenticationToken;
import org.springframework.test.context.ActiveProfiles;
import org.springframework.test.context.DynamicPropertyRegistry;
import org.springframework.test.context.DynamicPropertySource;
import org.testcontainers.postgresql.PostgreSQLContainer;

/**
 * Slice-0 spikes W79 and W80 against the pinned engine (1.0.0): when does a message find its catch, and can a call
 * activity carry the reservation ids of two stages. Findings: docs/architecture/spikes/. Ids are payment-order ones
 * (for example pmt-0001, LR-7781 for a limit reservation, H-4410 for a ledger hold).
 */
@SpringBootTest(properties = {
        "payment-process.downstream.payments-url=http://unused", "payment-process.downstream.ledger-url=http://unused",
        "horus.bpm.processes.jobs.poll-interval=100ms",
        "horus.bpm.processes.definitions.locations[0]=classpath:spike/spike-fork-wait.bpmn",
        "horus.bpm.processes.definitions.locations[1]=classpath:spike/spike-seq-wait.bpmn",
        "horus.bpm.processes.definitions.locations[2]=classpath:spike/spike-poll-loop.bpmn",
        "horus.bpm.processes.definitions.locations[3]=classpath:spike/spike-release-map.bpmn",
        "horus.bpm.processes.definitions.locations[4]=classpath:spike/spike-release-flat.bpmn",
        "horus.bpm.processes.definitions.locations[5]=classpath:spike/spike-res-literal.bpmn",
        "horus.bpm.processes.definitions.locations[6]=classpath:spike/spike-res-flat.bpmn",
        "horus.bpm.processes.definitions.locations[7]=classpath:spike/spike-res-absent.bpmn",
        "horus.bpm.processes.definitions.locations[8]=classpath:spike/spike-res-fallback.bpmn",
        "horus.bpm.processes.definitions.locations[9]=classpath:spike/spike-res-tolerant.bpmn",
        "horus.bpm.processes.security.role-permissions.ROLE_SPIKE=processes:start,processes:read,processes:message:correlate"})
@ActiveProfiles("dev")
class EngineSpikeTest {

    static final PostgreSQLContainer POSTGRES = new PostgreSQLContainer("postgres:17-alpine");

    static {
        POSTGRES.start();
    }

    @DynamicPropertySource
    static void props(DynamicPropertyRegistry r) {
        r.add("spring.datasource.url", () -> POSTGRES.getJdbcUrl() + "&currentSchema=payment_process");
        r.add("spring.datasource.username", POSTGRES::getUsername);
        r.add("spring.datasource.password", POSTGRES::getPassword);
    }

    /** What the stand-in steps saw. */
    static final class Probe {
        final Map<String, String> sendOutcome = new ConcurrentHashMap<>();
        final Map<String, String> store = new ConcurrentHashMap<>();
        final AtomicInteger reads = new AtomicInteger();
        final List<Map<String, Object>> captured = new CopyOnWriteArrayList<>();
        volatile int answerAfterReads = 0;

        void reset() {
            sendOutcome.clear();
            store.clear();
            reads.set(0);
            captured.clear();
            answerAfterReads = 0;
        }
    }

    @TestConfiguration
    static class Steps {
        @Bean
        JwtDecoder jwtDecoder() {
            return token -> {
                throw new IllegalStateException("not used");
            };
        }

        @Bean
        @Primary
        Probe probe() {
            return new Probe();
        }

        /** The rail send. mode=immediate answers inside the step, as the mock FAST does; mode=store only records it. */
        @Bean
        ServiceAdapter spikeSend(Probe probe, @Lazy MessageService messages) {
            return new ServiceAdapter() {
                @Override
                public String name() {
                    return "spike.send";
                }

                @Override
                public AdapterResult execute(AdapterCall call) {
                    String paymentId = String.valueOf(call.inputs().get("paymentId"));
                    String mode = String.valueOf(call.inputs().get("mode"));
                    if ("immediate".equals(mode)) {
                        signIn();
                        try {
                            MessageDelivery d = messages.correlate("spike-answer", paymentId, Map.of("status", "ACCEPTED"),
                                    "ans-" + paymentId);
                            probe.sendOutcome.put(paymentId, "DELIVERED");
                        } catch (MessageNotCorrelatedException e) {
                            probe.sendOutcome.put(paymentId, "REFUSED " + e.code());
                        } finally {
                            SecurityContextHolder.clearContext();
                        }
                    } else if ("store".equals(mode)) {
                        probe.store.put(paymentId, "ACCEPTED");
                    }
                    return AdapterResult.completed(Map.of("sent", true));
                }
            };
        }

        /** The authoritative read: the status enquiry, or the order record. */
        @Bean
        ServiceTaskHandler spikeRead(Probe probe) {
            return handler("spike.read", call -> {
                int n = probe.reads.incrementAndGet();
                String id = String.valueOf(call.inputs().get("paymentId"));
                boolean found = probe.store.containsKey(id) && n > probe.answerAfterReads;
                return HandlerResult.completed(Map.of("outcome", found ? "ACCEPTED" : "NOT_YET", "reads", n));
            });
        }

        @Bean
        ServiceTaskHandler spikeStageLimit() {
            return handler("spike.stageLimit", call -> HandlerResult.completed(Map.of("outcome", "WITHIN_LIMIT", "reasonCode", "",
                    "facts", Map.of("limitReservationId", "LR-7781", "remainingToday", 180_000))));
        }

        @Bean
        ServiceTaskHandler spikeStageReserve() {
            return handler("spike.stageReserve", call -> HandlerResult.completed(Map.of("outcome", "HELD", "reasonCode", "",
                    "facts", Map.of("holdId", "H-4410"))));
        }

        /** The fallback step: collects the ids the stages returned into one map. */
        @Bean
        ServiceTaskHandler spikeRecord() {
            return handler("spike.record", call -> HandlerResult.completed(Map.of("limitReservationId",
                    call.inputs().get("limitReservationId"), "holdId", call.inputs().get("holdId"))));
        }

        /** Builds the map from whole stage results; a stage that never ran is an empty map, so no id is a gap. */
        @Bean
        ServiceTaskHandler spikeRecordAll() {
            return handler("spike.recordAll", call -> {
                Map<String, Object> ids = new java.util.LinkedHashMap<>();
                for (Object stage : call.inputs().values()) {
                    if (stage instanceof Map<?, ?> m && m.get("facts") instanceof Map<?, ?> facts) {
                        facts.forEach((k, v) -> {
                            if (String.valueOf(k).endsWith("Id")) {
                                ids.put(String.valueOf(k), v);
                            }
                        });
                    }
                }
                return HandlerResult.completed(ids);
            });
        }

        @Bean
        ServiceTaskHandler spikeCaptureMap(Probe probe) {
            return handler("spike.captureMap", call -> {
                probe.captured.add(call.inputs());
                return HandlerResult.completed(Map.of("seen", true));
            });
        }

        @Bean
        ServiceTaskHandler spikeCaptureFlat(Probe probe) {
            return handler("spike.captureFlat", call -> {
                probe.captured.add(call.inputs());
                return HandlerResult.completed(Map.of("seen", true));
            });
        }

        private static ServiceTaskHandler handler(String name, Function<ServiceCall, HandlerResult> body) {
            return new ServiceTaskHandler() {
                @Override
                public String name() {
                    return name;
                }

                @Override
                public HandlerResult handle(ServiceCall call) {
                    return body.apply(call);
                }
            };
        }
    }

    @Autowired ProcessEngine engine;
    @Autowired MessageService messages;
    @Autowired Probe probe;

    static void signIn() {
        Jwt jwt = Jwt.withTokenValue("t").header("alg", "none").claim("tenant_id", "bank-a").claim("sub", "spike").build();
        SecurityContextHolder.getContext().setAuthentication(new JwtAuthenticationToken(jwt, List.of(new SimpleGrantedAuthority("ROLE_SPIKE"))));
    }

    @BeforeEach
    void setUp() {
        probe.reset();
        signIn();
    }

    @AfterEach
    void tearDown() {
        SecurityContextHolder.clearContext();
    }

    private ProcessInstance start(String key, String paymentId, String mode) {
        return engine.start(new StartRequest(key, paymentId, Map.of("paymentId", paymentId, "mode", mode), "start-" + paymentId));
    }

    private ProcessInstance awaitEnded(String id) throws InterruptedException {
        long end = System.nanoTime() + Duration.ofSeconds(20).toNanos();
        ProcessInstance i = engine.instance(id);
        while (System.nanoTime() < end && "RUNNING".equals(i.status())) {
            Thread.sleep(100);
            i = engine.instance(id);
        }
        return i;
    }

    private static void show(String label, Object value) {
        System.out.println("SPIKE " + label + ": " + value);
    }

    // ---- W79: message arming ----

    @Test
    void W79_a_message_before_the_instance_exists_is_refused_and_not_kept() throws Exception {
        assertThatThrownBy(() -> messages.correlate("spike-answer", "pmt-0001", Map.of("status", "ACCEPTED"), "early-1"))
                .isInstanceOf(MessageNotCorrelatedException.class);
        // The process starts afterwards and waits for ever on the answer (here until its timer): the early one is gone.
        ProcessInstance i = awaitEnded(start("spike-fork-wait", "pmt-0001", "none").id());
        show("W79 before-start", i.status() + " variables=" + i.variables().keySet());
        assertThat(i.variables()).doesNotContainKey("answer").containsKey("read");
    }

    @Test
    void W79_an_immediate_answer_is_delivered_when_the_catch_is_armed_on_a_forked_branch() throws Exception {
        ProcessInstance started = start("spike-fork-wait", "pmt-0002", "immediate");
        ProcessInstance i = awaitEnded(started.id());
        show("W79 fork+immediate", "send saw " + probe.sendOutcome + "; instance " + i.status() + " variables=" + i.variables());
        assertThat(probe.sendOutcome.get("pmt-0002")).isEqualTo("DELIVERED");
        assertThat(i.status()).isEqualTo("COMPLETED");
        assertThat(i.variables()).containsEntry("answer", "ACCEPTED").doesNotContainKey("read");
    }

    @Test
    void W79_an_immediate_answer_is_lost_when_the_catch_comes_after_the_send_step() throws Exception {
        ProcessInstance started = start("spike-seq-wait", "pmt-0003", "immediate");
        ProcessInstance i = awaitEnded(started.id());
        show("W79 sequential+immediate", "send saw " + probe.sendOutcome + "; instance " + i.status() + " variables=" + i.variables());
        assertThat(probe.sendOutcome.get("pmt-0003")).startsWith("REFUSED MESSAGE_NOT_CORRELATED");
        // Only the timer and the authoritative read end the wait.
        assertThat(i.variables()).doesNotContainKey("answer").containsKey("read");
    }

    @Test
    void W79_a_late_answer_after_the_arm_is_delivered_and_one_after_the_timer_is_refused() throws Exception {
        ProcessInstance started = start("spike-fork-wait", "pmt-0004", "none");
        Thread.sleep(500);
        MessageDelivery d = messages.correlate("spike-answer", "pmt-0004", Map.of("status", "ACCEPTED"), "late-1");
        ProcessInstance i = awaitEnded(started.id());
        show("W79 late-after-arm", d + "; instance " + i.status() + " variables=" + i.variables());
        assertThat(d.outcome()).isEqualTo(MessageDelivery.Outcome.DELIVERED);
        assertThat(i.variables()).containsEntry("answer", "ACCEPTED");

        ProcessInstance timed = awaitEnded(start("spike-fork-wait", "pmt-0005", "none").id());
        assertThat(timed.variables()).containsKey("read");
        assertThatThrownBy(() -> messages.correlate("spike-answer", "pmt-0005", Map.of("status", "ACCEPTED"), "late-2"))
                .isInstanceOf(MessageNotCorrelatedException.class);
        show("W79 after-timer", "refused; instance " + timed.status() + " variables=" + timed.variables());
    }

    @Test
    void W79_the_poll_loop_finds_the_answer_without_any_message() throws Exception {
        probe.answerAfterReads = 1; // the status enquiry sees the answer from the second read on
        ProcessInstance i = awaitEnded(start("spike-poll-loop", "pmt-0006", "store").id());
        show("W79 poll-loop", i.status() + " reads=" + probe.reads.get() + " variables=" + i.variables());
        assertThat(i.status()).isEqualTo("COMPLETED");
        assertThat(probe.reads.get()).isEqualTo(2);
        assertThat(((Map<?, ?>) i.variables().get("read")).get("outcome")).isEqualTo("ACCEPTED");
    }

    // ---- W80: reservations input mapping ----

    @Test
    void W80_an_object_literal_in_one_input_arrives_as_text_not_as_a_map() throws Exception {
        ProcessInstance i = awaitEnded(start("spike-res-literal", "pmt-0010", "none").id());
        show("W80 literal", i.status() + " captured=" + probe.captured);
        assertThat(probe.captured).hasSize(1);
        assertThat(probe.captured.get(0).get("reservations")).isInstanceOf(String.class);
    }

    @Test
    void W80_two_flat_inputs_with_nested_paths_carry_the_ids_of_two_stages() throws Exception {
        ProcessInstance i = awaitEnded(start("spike-res-flat", "pmt-0011", "none").id());
        show("W80 flat", i.status() + " captured=" + probe.captured);
        assertThat(i.status()).isEqualTo("COMPLETED");
        assertThat(probe.captured).containsExactly(Map.of("limitReservationId", "LR-7781", "holdId", "H-4410"));
    }

    @Test
    void W80_a_path_to_an_id_that_was_never_set_fails_the_call_step() throws Exception {
        String outcome;
        try {
            ProcessInstance i = awaitEnded(start("spike-res-absent", "pmt-0012", "none").id());
            outcome = "instance " + i.status() + " tokens=" + i.tokens();
        } catch (RuntimeException e) {
            outcome = e.getClass().getSimpleName() + ": " + e.getMessage();
        }
        show("W80 absent", outcome + " captured=" + probe.captured);
        assertThat(probe.captured).isEmpty();
    }

    @Test
    void W80_the_fallback_step_builds_one_map_that_crosses_the_call() throws Exception {
        ProcessInstance i = awaitEnded(start("spike-res-fallback", "pmt-0013", "none").id());
        show("W80 fallback", i.status() + " captured=" + probe.captured);
        assertThat(i.status()).isEqualTo("COMPLETED");
        assertThat(probe.captured).hasSize(1);
        assertThat(probe.captured.get(0).get("reservations")).isEqualTo(Map.of("limitReservationId", "LR-7781", "holdId", "H-4410"));
    }

    @Test
    void W80_whole_stage_results_with_an_empty_default_tolerate_a_stage_that_never_ran() throws Exception {
        // reserve never ran (the hold was not reached): its result starts as an empty map, so only the limit id is carried
        ProcessInstance started = engine.start(new StartRequest("spike-res-tolerant", "pmt-0014",
                Map.of("paymentId", "pmt-0014", "reserve", Map.of()), "start-pmt-0014"));
        ProcessInstance i = awaitEnded(started.id());
        show("W80 tolerant", i.status() + " captured=" + probe.captured);
        assertThat(i.status()).isEqualTo("COMPLETED");
        assertThat(probe.captured).hasSize(1);
        assertThat(probe.captured.get(0).get("reservations")).isEqualTo(Map.of("limitReservationId", "LR-7781"));
    }
}
