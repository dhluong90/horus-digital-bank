package com.horus.bap.payments.application.service;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyInt;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.ArgumentMatchers.isNull;
import static org.mockito.ArgumentMatchers.nullable;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

import com.horus.bap.payments.application.port.in.ActivityUseCase;
import com.horus.bap.payments.application.port.in.RecallUseCase;
import com.horus.bap.payments.application.port.out.CoreEntries;
import com.horus.bap.payments.application.port.out.OrderReferences;
import com.horus.bap.payments.application.port.out.OrderReferences.Brief;
import com.horus.bap.payments.application.port.out.OrderReferences.NotSent;
import com.horus.bap.payments.application.port.out.OrderReferences.Position;
import com.horus.bap.payments.application.port.out.RecallStore;
import com.horus.bap.payments.config.M4Properties;
import com.horus.bap.commons.money.Money;
import java.time.Clock;
import java.time.Instant;
import java.time.ZoneOffset;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Random;
import java.util.Set;
import java.util.stream.IntStream;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

/** Payments that were not sent, between the entries of the core, page by page (#752). */
class ActivityNotSentTest {

    private static final String T = "bank-a";
    private static final Instant NOW = Instant.parse("2026-12-28T04:00:00Z");
    private static final Comparator<NotSent> NEWEST = Comparator.comparing(NotSent::at).thenComparing(x -> x.payment().paymentId()).reversed();

    private final CoreEntries core = mock(CoreEntries.class);
    private final OrderReferences references = mock(OrderReferences.class);
    private final MaskedPayees payees = mock(MaskedPayees.class);
    private final List<CoreEntries.Entry> booked = new ArrayList<>();
    private final List<NotSent> unsent = new ArrayList<>();
    private ActivityService service;

    @BeforeEach
    void aCoreWithItsOwnCursorAndTheOrders() {
        when(core.list(any(), any(), any(), any(), isNull(), nullable(String.class), anyInt())).thenAnswer(i -> {
            int from = i.getArgument(5) == null ? 0 : Integer.parseInt(((String) i.getArgument(5)).substring("core.".length()));
            int to = Math.min(booked.size(), from + (int) i.getArgument(6));
            boolean more = to < booked.size();
            return Optional.of(new CoreEntries.Page(List.copyOf(booked.subList(from, to)), more ? "core." + to : null, more, null));
        });
        when(references.notSent(any(), any(), any(), any(), any(), any(), anyInt())).thenAnswer(i -> {
            Position before = i.getArgument(3);
            Instant from = i.getArgument(4);
            return unsent.stream().sorted(NEWEST).filter(x -> !x.at().isBefore(from)).filter(x -> x.at().isBefore(before.at())
                    || x.at().equals(before.at()) && x.payment().paymentId().compareTo(before.paymentId()) < 0).limit((int) i.getArgument(6)).toList();
        });
        when(payees.asConfirmed(anyString(), any(List.class))).thenReturn(Map.of());
        service = new ActivityService(core, references, mock(com.horus.bap.payments.application.port.out.OrderV2Store.class), payees,
                mock(RecallStore.class), mock(RecallUseCase.class), Clock.fixed(NOW, ZoneOffset.UTC), ZoneOffset.UTC,
                new M4Properties.Activity(20, 50, 12, 5, Set.of("SCHEDULE_CANCELLED")));
    }

    private ActivityUseCase.Page page(String cursor, int limit) {
        return service.activity(T, "C-1001", "acc-1", cursor, limit);
    }

    private static CoreEntries.Entry entry(int n, Instant at) {
        return new CoreEntries.Entry("ENT-" + n, "acc-1", "DEBIT", Money.ofMinor("SGD", 100), "PAYMENT", null, null, at, "HUB-" + n, null, null, null, null);
    }

    private static NotSent unsent(int n, Instant at) {
        return new NotSent(at, new Brief("pmt_" + n, "SG_P2P", "REJECTED", null, null, null, null, "acc-1", Money.ofMinor("SGD", 100300), at, null, null,
                false, null));
    }

    private static Instant ago(long minutes) {
        return NOW.minusSeconds(minutes * 60);
    }

    @Test
    void eachPageHoldsThePaymentsBetweenItsEntriesAndTheLastPageTheOldest() {
        booked.addAll(List.of(entry(1, ago(10)), entry(2, ago(30)), entry(3, ago(50))));
        unsent.addAll(List.of(unsent(1, ago(5)), unsent(2, ago(20)), unsent(3, ago(40)), unsent(4, ago(90))));
        ActivityUseCase.Page first = page(null, 2);
        assertThat(first.notSent()).extracting(x -> x.payment().paymentId()).containsExactly("pmt_1", "pmt_2");
        assertThat(first.hasNext()).isTrue();
        ActivityUseCase.Page second = page(first.nextCursor(), 2);
        assertThat(second.data()).extracting(i -> i.entryId()).containsExactly("ENT-3");
        assertThat(second.notSent()).extracting(x -> x.payment().paymentId()).containsExactly("pmt_3", "pmt_4");
        assertThat(second.hasNext()).isFalse();
        assertThat(second.nextCursor()).isNull();
    }

    @Test
    void anAccountWithoutEntriesStillListsThemPageByPage() {
        IntStream.range(0, 5).forEach(n -> unsent.add(unsent(n, ago(7)))); // all at one instant
        ActivityUseCase.Page first = page(null, 2);
        ActivityUseCase.Page second = page(first.nextCursor(), 2);
        ActivityUseCase.Page third = page(second.nextCursor(), 2);
        assertThat(List.of(first, second, third)).flatExtracting(ActivityUseCase.Page::notSent).extracting(x -> x.payment().paymentId())
                .containsExactly("pmt_4", "pmt_3", "pmt_2", "pmt_1", "pmt_0");
        assertThat(third.hasNext()).isFalse();
    }

    @Test
    void anyMixIsListedOnceInOrderWhateverThePageSize() {
        Random random = new Random(752);
        for (int run = 0; run < 300; run++) {
            booked.clear();
            unsent.clear();
            random.ints(random.nextInt(12), 0, 15).boxed().sorted().forEach(m -> booked.add(entry(booked.size(), ago(m))));
            random.ints(random.nextInt(12), 0, 15).forEach(m -> unsent.add(unsent(unsent.size(), ago(m))));
            int limit = 1 + random.nextInt(4);
            List<String> entries = new ArrayList<>();
            List<NotSent> listed = new ArrayList<>();
            Instant bound = Instant.MAX;
            String cursor = null;
            int pages = 0;
            do {
                ActivityUseCase.Page p = page(cursor, limit);
                p.data().forEach(i -> entries.add(i.entryId()));
                assertThat(p.notSent()).hasSizeLessThanOrEqualTo(limit);
                for (NotSent x : p.notSent()) {
                    assertThat(x.at()).isBeforeOrEqualTo(bound); // never above what an earlier page already showed
                }
                listed.addAll(p.notSent());
                bound = p.notSent().isEmpty() ? bound : p.notSent().getLast().at();
                assertThat(p.hasNext()).isEqualTo(p.nextCursor() != null);
                cursor = p.nextCursor();
            } while (cursor != null && ++pages < 50);
            assertThat(cursor).isNull();
            assertThat(entries).containsExactlyElementsOf(booked.stream().map(CoreEntries.Entry::entryId).toList());
            assertThat(new HashSet<>(listed)).hasSameSizeAs(listed);
            assertThat(listed).containsExactlyElementsOf(unsent.stream().sorted(NEWEST).toList());
        }
    }

    @Test
    void aPaymentWithAnEntryIsToldByItsEntryAlone() {
        booked.add(entry(1, ago(10)));
        unsent.add(unsent(1, ago(11)));
        when(references.byReference(any(), any(), any())).thenReturn(Map.of("HUB-1", unsent.getFirst().payment()));
        assertThat(page(null, 5).notSent()).isEmpty();
    }

    @Test
    void aCursorOfTheCoreAloneGoesOnWithoutThemAndABrokenOneIsRefused() {
        booked.addAll(List.of(entry(1, ago(10)), entry(2, ago(30))));
        unsent.add(unsent(1, ago(40)));
        ActivityUseCase.Page old = page("core.1", 5);
        assertThat(old.data()).hasSize(1);
        assertThat(old.notSent()).isEmpty();
        for (String broken : List.of("n1.", "n1.x..", "n1.-5..", "n1.99999999999999999999..", "n1.9223372036854775807..", "n1.5.a'b.")) {
            assertThatThrownBy(() -> page(broken, 5)).as(broken).isInstanceOf(IllegalArgumentException.class);
        }
    }
}
