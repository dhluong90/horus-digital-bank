package com.horus.bap.payments.application.service;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import com.horus.bap.commons.web.ProblemException;
import com.horus.bap.payments.application.port.in.ControlUseCase.ApproveBlock;
import com.horus.bap.payments.application.port.in.ControlUseCase.CreateBlock;
import com.horus.bap.payments.application.port.in.ControlUseCase.SetKillSwitch;
import com.horus.bap.payments.application.port.out.ControlStore;
import com.horus.bap.payments.application.port.out.EventPublisher;
import com.horus.bap.payments.domain.model.BlockStatus;
import com.horus.bap.payments.domain.model.ControlAuditEntry;
import com.horus.bap.payments.domain.model.ControlEvaluation;
import com.horus.bap.payments.domain.model.PaymentBlock;
import com.horus.bap.payments.domain.model.PaymentControl;
import com.horus.bap.payments.domain.model.PaymentOrder;
import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.time.ZoneId;
import java.time.ZoneOffset;
import java.util.Set;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.concurrent.atomic.AtomicInteger;
import org.junit.jupiter.api.Test;

class ControlServiceTest {

    private static final Duration LAPSE = Duration.ofHours(24);

    private static final class MutableClock extends Clock {
        private Instant now;

        MutableClock(Instant initial) {
            this.now = initial;
        }

        void advanceSeconds(long seconds) {
            this.now = this.now.plusSeconds(seconds);
        }

        @Override
        public ZoneId getZone() {
            return ZoneOffset.UTC;
        }

        @Override
        public Clock withZone(ZoneId zone) {
            return this;
        }

        @Override
        public Instant instant() {
            return now;
        }
    }

    private static final class InMemoryControlStore implements ControlStore {
        private final Map<String, PaymentControl> controls = new HashMap<>();
        private final Clock databaseClock;

        InMemoryControlStore(Clock databaseClock) {
            this.databaseClock = databaseClock;
        }

        @Override
        public Instant now() {
            return databaseClock.instant();
        }
        private final Map<String, PaymentBlock> blocks = new HashMap<>();
        private final List<ControlAuditEntry> audits = new ArrayList<>();

        @Override
        public Optional<PaymentControl> findControl(String tenantId, String partyId) {
            return Optional.ofNullable(controls.get(tenantId + ":" + partyId));
        }

        @Override
        public Optional<PaymentControl> findControlForUpdate(String tenantId, String partyId) {
            return findControl(tenantId, partyId);
        }

        @Override
        public boolean upsertControl(PaymentControl control, long expectedVersion) {
            String key = control.tenantId() + ":" + control.partyId();
            PaymentControl existing = controls.get(key);
            long current = existing == null ? 0L : existing.version();
            if (current != expectedVersion) {
                return false;
            }
            controls.put(key, control);
            return true;
        }

        @Override
        public void lockBlocksOf(String tenantId, String partyId) {
            // One thread: nothing to wait for.
        }

        @Override
        public void insertBlock(PaymentBlock block) {
            blocks.put(block.tenantId() + ":" + block.blockId(), block);
        }

        @Override
        public Optional<PaymentBlock> findBlock(String tenantId, String blockId) {
            return Optional.ofNullable(blocks.get(tenantId + ":" + blockId));
        }

        @Override
        public Optional<PaymentBlock> findBlockForUpdate(String tenantId, String blockId) {
            return findBlock(tenantId, blockId);
        }

        @Override
        public boolean updateBlock(PaymentBlock updated, long expectedVersion) {
            String key = updated.tenantId() + ":" + updated.blockId();
            PaymentBlock existing = blocks.get(key);
            if (existing == null || existing.version() != expectedVersion) {
                return false;
            }
            blocks.put(key, updated);
            return true;
        }

        @Override
        public List<PaymentBlock> findEffectiveCandidateBlocks(String tenantId, String partyId) {
            return blocks.values().stream()
                .filter(b -> b.tenantId().equals(tenantId))
                .filter(b -> b.partyId() == null || b.partyId().equals(partyId))
                .filter(b -> b.status() == BlockStatus.PENDING_APPROVAL || b.status() == BlockStatus.APPROVED)
                .toList();
        }

        @Override
        public List<PaymentBlock> findLapsingBlocksForUpdate(String tenantId, Instant now) {
            return blocks.values().stream()
                .filter(b -> b.tenantId().equals(tenantId))
                .filter(b -> b.status() == BlockStatus.PENDING_APPROVAL && !now.isBefore(b.expiresAt()))
                .toList();
        }

        @Override
        public List<PaymentBlock> listBlocks(String tenantId, String partyId) {
            return blocks.values().stream().filter(b -> b.tenantId().equals(tenantId)).toList();
        }

        @Override
        public void insertAudit(ControlAuditEntry entry) {
            audits.add(entry);
        }

        @Override
        public List<ControlAuditEntry> listAudit(String tenantId, String partyId, int limit) {
            return audits.stream().filter(a -> a.tenantId().equals(tenantId)).limit(limit).toList();
        }
    }

    private static final class RecordingEvents implements EventPublisher {
        final List<String> types = new ArrayList<>();

        @Override
        public void orderChanged(String type, PaymentOrder order, String correlationId) {
        }

        @Override
        public void controlChanged(String type, String tenantId, String subjectId, String correlationId, Map<String, Object> data) {
            types.add(type);
        }

        @Override
        public void orderV2Changed(String type, com.horus.bap.payments.domain.model.v2.PaymentOrderV2 order,
                                   com.horus.bap.payments.domain.model.v2.OrderStateV2 previous, String correlationId) {
        }

        @Override
        public void limitChanged(String type, String tenantId, String subjectId, String correlationId, Map<String, Object> data) {
        }
    }

    @Test
    void unapprovedBlockRefusesTargetTypeUntilLapseThenRestoresAccess() {
        MutableClock clock = new MutableClock(Instant.parse("2026-11-29T01:00:00Z"));
        InMemoryControlStore store = new InMemoryControlStore(clock);
        RecordingEvents events = new RecordingEvents();
        AtomicInteger seq = new AtomicInteger();
        ControlService service = new ControlService(store, events, clock, () -> String.format("%026d", seq.incrementAndGet()),
            new SwitchTypes(Set.of("SG_P2P"), Map.of(), Set.of()), LAPSE);

        PaymentBlock block = service.createBlock(new CreateBlock(
            "bank-a", "C-1001", "SG_P2P", "Suspected social engineering",
            clock.instant().plusSeconds(300), "op-maker", "corr-1"));
        assertThat(block.status()).isEqualTo(BlockStatus.PENDING_APPROVAL);

        ControlEvaluation p2pBlocked = service.evaluate("bank-a", "C-1001", "SG_P2P", "corr-2");
        assertThat(p2pBlocked.allowed()).isFalse();
        assertThat(p2pBlocked.reasonCode()).isEqualTo("PAYMENT_BLOCKED");

        ControlEvaluation otherAllowed = service.evaluate("bank-a", "C-1001", "INTERNAL_TRANSFER", "corr-3");
        assertThat(otherAllowed.allowed()).isTrue();

        clock.advanceSeconds(301);
        ControlEvaluation afterLapse = service.evaluate("bank-a", "C-1001", "SG_P2P", "corr-4");
        assertThat(afterLapse.allowed()).isTrue();
        assertThat(service.getBlock("bank-a", block.blockId()).status()).isEqualTo(BlockStatus.LAPSED);
        assertThat(events.types).containsExactly("payments.control.block-created.v1", "payments.control.block-lapsed.v1");
        assertThat(store.listAudit("bank-a", "C-1001", 10)).extracting(ControlAuditEntry::action)
            .containsExactly("BLOCK_CREATED", "BLOCK_LAPSED");
    }

    @Test
    void killSwitchRefusesAllPaymentTypesAndEnforcesFourEyesOnBlockApproval() {
        MutableClock clock = new MutableClock(Instant.parse("2026-11-29T01:00:00Z"));
        InMemoryControlStore store = new InMemoryControlStore(clock);
        RecordingEvents events = new RecordingEvents();
        AtomicInteger seq = new AtomicInteger();
        ControlService service = new ControlService(store, events, clock, () -> String.format("%026d", seq.incrementAndGet()),
            new SwitchTypes(Set.of("SG_P2P"), Map.of(), Set.of()), LAPSE);

        service.setKillSwitch(new SetKillSwitch("bank-a", "C-1001", 0L, true, "Customer reported lost phone", "C-1001", "corr-1"));
        assertThat(service.evaluate("bank-a", "C-1001", "SG_P2P", "c1").reasonCode()).isEqualTo("DIGITAL_PAYMENTS_FROZEN");
        assertThat(service.evaluate("bank-a", "C-1001", "INTERNAL_TRANSFER", "c2").reasonCode()).isEqualTo("DIGITAL_PAYMENTS_FROZEN");

        PaymentBlock block = service.createBlock(new CreateBlock(
            "bank-a", "C-1002", null, "Compliance hold", clock.instant().plusSeconds(60), "op-maker", "corr-2"));
        assertThatThrownBy(() -> service.approveBlock(new ApproveBlock("bank-a", block.blockId(), 1L, "op-maker", "corr-3", null, Set.of())))
            .isInstanceOf(FourEyesViolation.class);
        PaymentBlock approved = service.approveBlock(new ApproveBlock("bank-a", block.blockId(), 1L, "op-checker", "corr-4", null, Set.of()));
        assertThat(approved.status()).isEqualTo(BlockStatus.APPROVED);

        clock.advanceSeconds(120);
        ControlEvaluation stillBlocked = service.evaluate("bank-a", "C-1002", "SG_FAST", "corr-5");
        assertThat(stillBlocked.allowed()).isFalse();
        assertThat(stillBlocked.reasonCode()).isEqualTo("PAYMENT_BLOCKED");
    }

    @Test
    void theEndOfABlockIsCountedByTheDatabaseClock() {
        Instant database = Instant.parse("2026-11-29T01:00:00Z");
        // This replica runs an hour ahead; the block does not.
        ControlService service = new ControlService(new InMemoryControlStore(new MutableClock(database)), new RecordingEvents(),
            new MutableClock(database.plusSeconds(3600)), () -> "1", new SwitchTypes(Set.of("SG_P2P"), Map.of(), Set.of()), LAPSE);

        assertThat(service.createBlock(new CreateBlock("bank-a", "C-1001", null, "Lost phone", null, "op-maker", "c-1", null, null, 600L))
            .expiresAt()).isEqualTo(database.plusSeconds(600));
        assertThat(service.createBlock(new CreateBlock("bank-a", "C-1001", null, "Lost phone", database.plusSeconds(600), "op-maker", "c-2"))
            .createdAt()).isEqualTo(database);
        for (Instant end : List.of(database, database.minusSeconds(1), database.plus(LAPSE).plusSeconds(1))) {
            assertThatThrownBy(() -> service.createBlock(new CreateBlock("bank-a", "C-1001", null, "Lost phone", end, "op-maker", "c-3")))
                .isInstanceOf(ProblemException.class);
        }
    }

    @Test
    void theBanksOwnTimeIsTheEndOfABlockThatAsksForNoneAndTheLongestOneMayAskFor() {
        MutableClock clock = new MutableClock(Instant.parse("2026-11-29T01:00:00Z"));
        for (int hours : List.of(24, 72)) {
            Duration lapse = Duration.ofHours(hours);
            ControlService service = new ControlService(new InMemoryControlStore(clock), new RecordingEvents(), clock, () -> "1",
                new SwitchTypes(Set.of("SG_P2P"), Map.of(), Set.of()), lapse);
            assertThat(service.createBlock(asks(null)).expiresAt()).isEqualTo(clock.instant().plus(lapse));
            assertThat(service.createBlock(asks(lapse.toSeconds())).expiresAt()).isEqualTo(clock.instant().plus(lapse));
            for (long seconds : new long[] {0, -1, lapse.toSeconds() + 1, Long.MAX_VALUE}) {
                assertThatThrownBy(() -> service.createBlock(asks(seconds))).isInstanceOf(ProblemException.class);
            }
        }
    }

    /** Two end times are two different wishes: refused, not one of them quietly dropped. */
    @Test
    void aBlockWithBothWaysToGiveTheEndTimeIsRefused() {
        MutableClock clock = new MutableClock(Instant.parse("2026-11-29T01:00:00Z"));
        ControlService service = new ControlService(new InMemoryControlStore(clock), new RecordingEvents(), clock, () -> "1",
            new SwitchTypes(Set.of("SG_P2P"), Map.of(), Set.of()), LAPSE);
        assertThatThrownBy(() -> service.createBlock(new CreateBlock("bank-a", "C-1001", null, "Lost phone", clock.instant().plusSeconds(600),
            "op-maker", "c-1", null, null, 600L))).isInstanceOfSatisfying(ProblemException.class,
                e -> assertThat(e.code()).isEqualTo("VALIDATION_FAILED"));
    }

    @Test
    void aLimitUnderAnHourIsNamedInSeconds() {
        MutableClock clock = new MutableClock(Instant.parse("2026-11-29T01:00:00Z"));
        ControlService service = new ControlService(new InMemoryControlStore(clock), new RecordingEvents(), clock, () -> "1",
            new SwitchTypes(Set.of("SG_P2P"), Map.of(), Set.of()), Duration.ofMinutes(30));
        assertThatThrownBy(() -> service.createBlock(new CreateBlock("bank-a", "C-1001", null, "Lost phone", clock.instant().plusSeconds(1801),
            "op-maker", "c-1"))).isInstanceOfSatisfying(ProblemException.class,
                e -> assertThat(e.violations().toString()).contains("at most 1800 seconds away"));
    }

    private static CreateBlock asks(Long lapseAfterSeconds) {
        return new CreateBlock("bank-a", "C-1001", null, "Lost phone", null, "op-maker", "c-1", null, null, lapseAfterSeconds);
    }

    @Test
    void aBlockWithoutACustomerIsRefusedInTheServiceToo() {
        MutableClock clock = new MutableClock(Instant.parse("2026-11-29T01:00:00Z"));
        ControlService service = new ControlService(new InMemoryControlStore(clock), new RecordingEvents(), clock, () -> "1",
            new SwitchTypes(Set.of("SG_P2P"), Map.of(), Set.of()), LAPSE);
        for (String nobody : new String[] {null, "", "  "}) {
            assertThatThrownBy(() -> service.createBlock(new CreateBlock("bank-a", nobody, null, "Hub incident", null, "op-maker", "c-1", null,
                null, null))).isInstanceOf(ProblemException.class);
        }
    }
}
