package com.horus.bap.payments.application.service;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyInt;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.times;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

import com.horus.bap.commons.web.ProblemException;
import com.horus.bap.payments.application.port.in.MatchUseCase;
import com.horus.bap.payments.application.port.in.Paged;
import com.horus.bap.payments.application.port.out.MatchScheduleStore;
import com.horus.bap.payments.config.MatchScheduleProperties;
import com.horus.bap.payments.domain.model.ops.MatchRun;
import com.horus.bap.payments.domain.model.ops.OpsActor;
import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.time.LocalDate;
import java.time.LocalTime;
import java.time.ZoneId;
import java.time.ZoneOffset;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.concurrent.ConcurrentHashMap;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.mockito.ArgumentCaptor;

/**
 * The daily match (#734) on a movable clock: the normal morning, a copy down at 06:00, a report that is late, two copies, a manual start beside
 * the timer and the bank's time zone. Bank A matches the day before at 06:00 Singapore time.
 */
class DailyMatchServiceTest {

    static final ZoneId SG = ZoneId.of("Asia/Singapore");
    static final String BANK = "bank-a";
    static final LocalDate DEC27 = LocalDate.of(2026, 12, 27);

    /** The shared rows of {@code pay_match_schedule}, with the same claim, lease and give-up rules as the database. */
    static final class MemoryStore implements MatchScheduleStore, MatchScheduleStore.Tenants {
        final Map<String, Instant> seen = new ConcurrentHashMap<>();
        final Map<LocalDate, Row> rows = new ConcurrentHashMap<>();
        final List<LocalDate> matchedByHand = new ArrayList<>();

        static final class Row {
            Instant dueAt;
            String state = "PENDING";
            int attempts;
            Instant next;
            Instant lease;
            Instant first;
            String reason;
            String runId;
        }

        @Override
        public synchronized Instant firstSeen(String t, Instant now) {
            return seen.computeIfAbsent(t, k -> now);
        }

        @Override
        public synchronized boolean ensure(String t, LocalDate d, Instant dueAt, Instant now) {
            if (rows.containsKey(d)) {
                return false;
            }
            Row r = new Row();
            r.dueAt = dueAt;
            r.next = dueAt;
            rows.put(d, r);
            return true;
        }

        @Override
        public synchronized void markDone(String t, LocalDate d, String runId, Instant now) {
            Row r = rows.get(d);
            if (r != null && r.state.equals("PENDING")) {
                r.state = "DONE";
                r.runId = runId;
                r.lease = null;
            }
        }

        @Override
        public synchronized Optional<Due> claim(String t, Instant now, Duration lease) {
            return rows.entrySet().stream().filter(e -> e.getValue().state.equals("PENDING") && !e.getValue().next.isAfter(now)
                    && (e.getValue().lease == null || !e.getValue().lease.isAfter(now))).sorted(Map.Entry.comparingByKey()).findFirst().map(e -> {
                e.getValue().lease = now.plus(lease);
                e.getValue().attempts++;
                e.getValue().first = e.getValue().first == null ? now : e.getValue().first;
                return new Due(t, e.getKey(), e.getValue().dueAt, e.getValue().attempts, e.getValue().first);
            });
        }

        @Override
        public void succeeded(String t, LocalDate d, String runId, Instant now) {
            markDone(t, d, runId, now);
        }

        @Override
        public synchronized void retryLater(String t, LocalDate d, String reason, Instant next, Instant now) {
            Row r = rows.get(d);
            r.next = next;
            r.lease = null;
            r.reason = reason;
        }

        @Override
        public synchronized void giveUp(String t, LocalDate d, String reason, Instant now) {
            Row r = rows.get(d);
            r.state = "GAVE_UP";
            r.lease = null;
            r.reason = reason;
        }

        @Override
        public synchronized List<Missed> missed(String t, int limit) {
            return rows.entrySet().stream().filter(e -> e.getValue().state.equals("GAVE_UP") && !matchedByHand.contains(e.getKey()))
                    .map(e -> new Missed(t, e.getKey(), e.getValue().dueAt, e.getValue().attempts, e.getValue().reason, e.getValue().next)).toList();
        }

        @Override
        public List<String> tenants() {
            return List.of(BANK);
        }
    }

    /** A clock the test moves. */
    static final class Moving extends Clock {
        Instant now;

        Moving(Instant now) {
            this.now = now;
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

    MemoryStore store;
    Moving clock;
    MatchUseCase match;
    MatchRun closedRun;
    MatchScheduleProperties props;

    static Instant sg(String local) {
        return java.time.LocalDateTime.parse(local).atZone(SG).toInstant();
    }

    DailyMatchService service() {
        return new DailyMatchService(store, store, match, props, clock, SG);
    }

    @BeforeEach
    void setUp() {
        store = new MemoryStore();
        match = mock(MatchUseCase.class);
        closedRun = mock(MatchRun.class);
        when(closedRun.runId()).thenReturn("mrn_1");
        when(closedRun.dayStatus()).thenReturn("CLOSED");
        when(match.run(anyString(), any(LocalDate.class), any(OpsActor.class))).thenReturn(new MatchUseCase.RunResult(closedRun, true));
        when(match.runs(anyString(), any(LocalDate.class), any(), anyInt())).thenReturn(new Paged<>(List.of(), null));
        props = new MatchScheduleProperties(true, LocalTime.of(6, 0), 3, Duration.ofMinutes(15), Duration.ofHours(2), Duration.ofMinutes(10),
                Duration.ofMinutes(1));
        clock = new Moving(sg("2026-12-27T20:00:00"));
    }

    /** A normal morning: nothing before 06:00 Singapore time, then the day before is matched once, by the system. */
    @Test
    void theDayBeforeIsMatchedOnceAtSixInTheMorningByTheSystem() {
        DailyMatchService daily = service();
        daily.tick(); // the evening before: the timer sees the bank
        clock.now = sg("2026-12-28T05:59:00");
        daily.tick();
        verify(match, never()).run(anyString(), any(), any());

        clock.now = sg("2026-12-28T06:00:00");
        daily.tick();
        daily.tick();
        clock.now = sg("2026-12-28T06:01:00");
        daily.tick();

        ArgumentCaptor<OpsActor> actor = ArgumentCaptor.forClass(OpsActor.class);
        verify(match, times(1)).run(eq(BANK), eq(DEC27), actor.capture());
        assertThat(actor.getValue().id()).isEqualTo(OpsActor.SYSTEM_DAILY_MATCH);
        assertThat(actor.getValue().roleName()).isEqualTo("SYSTEM");
        assertThat(store.rows.get(DEC27).state).isEqualTo("DONE");
    }

    /** The service was down at 06:00 and is back at 09:30: it matches 27 Dec once. A day before the timer first started is left alone. */
    @Test
    void aServiceThatWasDownCatchesUpOnceAndNeverBeforeTheTimerStarted() {
        clock.now = sg("2026-12-26T12:00:00");
        service().tick(); // first seen on 26 Dec
        clock.now = sg("2026-12-28T09:30:00");
        service().tick();
        service().tick();
        verify(match, times(1)).run(eq(BANK), eq(DEC27), any());
        // 26 Dec was due on 27 Dec 06:00, after the timer started at 26 Dec 12:00: it runs too, and no older day does
        verify(match, times(1)).run(eq(BANK), eq(LocalDate.of(2026, 12, 26)), any());
        verify(match, never()).run(eq(BANK), eq(LocalDate.of(2026, 12, 25)), any());
    }

    /** A demo or acceptance stack that runs past 06:00: the timer touches only the day before, never today, which the demo script matches itself. */
    @Test
    void theTimerNeverMatchesTodayOrADayInTheFuture() {
        service().tick();
        for (Instant t = sg("2026-12-28T05:00:00"); !t.isAfter(sg("2026-12-28T23:59:00")); t = t.plus(Duration.ofMinutes(30))) {
            clock.now = t;
            service().tick();
        }
        verify(match, never()).run(anyString(), eq(LocalDate.of(2026, 12, 28)), any());
        verify(match, never()).run(anyString(), eq(LocalDate.of(2026, 12, 29)), any());
        verify(match, times(1)).run(anyString(), eq(DEC27), any());
    }

    @Test
    void aFirstStartAfterTheSetTimeDoesNotMatchOldDays() {
        clock.now = sg("2026-12-28T10:00:00");
        service().tick();
        verify(match, never()).run(anyString(), any(), any());
    }

    /** The hub's report is late: tried again every 15 minutes, matched when it comes. */
    @Test
    void aLateReportIsTriedAgainEveryFifteenMinutes() {
        service().tick();
        when(match.run(anyString(), any(LocalDate.class), any(OpsActor.class)))
                .thenThrow(ProblemException.unavailable("HUB_REPORT_INCOMPLETE", "not in full"))
                .thenReturn(new MatchUseCase.RunResult(closedRun, true));
        clock.now = sg("2026-12-28T06:00:00");
        DailyMatchService daily = service();
        daily.tick();
        clock.now = sg("2026-12-28T06:10:00");
        daily.tick();
        verify(match, times(1)).run(anyString(), any(), any());
        assertThat(store.rows.get(DEC27).state).isEqualTo("PENDING");

        clock.now = sg("2026-12-28T06:15:00");
        daily.tick();
        verify(match, times(2)).run(anyString(), any(), any());
        assertThat(store.rows.get(DEC27).state).isEqualTo("DONE");
        assertThat(daily.missed(BANK)).isEmpty();
    }

    /** A report the hub has not closed is not the day's result: it is tried again, and after two hours the day shows as did not run. */
    @Test
    void aReportThatStaysOpenForTwoHoursShowsAsDidNotRun() {
        service().tick();
        MatchRun open = mock(MatchRun.class);
        when(open.runId()).thenReturn("mrn_open");
        when(open.dayStatus()).thenReturn("OPEN");
        when(match.run(anyString(), any(LocalDate.class), any(OpsActor.class))).thenReturn(new MatchUseCase.RunResult(open, true));
        DailyMatchService daily = service();
        for (Instant t = sg("2026-12-28T06:00:00"); !t.isAfter(sg("2026-12-28T08:30:00")); t = t.plus(Duration.ofMinutes(5))) {
            clock.now = t;
            daily.tick();
        }
        assertThat(store.rows.get(DEC27).state).isEqualTo("GAVE_UP");
        assertThat(daily.missed(BANK)).extracting(MatchScheduleStore.Missed::businessDate).containsExactly(DEC27);
        // 06:00, 06:15, ... 08:00: nine tries inside two hours, none after
        verify(match, times(9)).run(anyString(), any(), any());
        // an operator matches the day by hand: the notice goes
        store.matchedByHand.add(DEC27);
        assertThat(daily.missed(BANK)).isEmpty();
    }

    @Test
    void aHubThatGivesNoReportIsNotTriedAgain() {
        service().tick();
        when(match.run(anyString(), any(LocalDate.class), any(OpsActor.class)))
                .thenThrow(ProblemException.unprocessable("CAPABILITY_NOT_SUPPORTED", "Not supported", "no report"));
        clock.now = sg("2026-12-28T06:00:00");
        service().tick();
        assertThat(store.rows.get(DEC27).state).isEqualTo("GAVE_UP");
    }

    /** Two copies of the service looking at the same minute, one of them while the other is in the middle of the match: one run. */
    @Test
    void twoCopiesOfTheServiceGiveOneRun() {
        DailyMatchService second = service();
        service().tick();
        clock.now = sg("2026-12-28T06:00:00");
        int[] insideCopy = {0};
        when(match.run(anyString(), any(LocalDate.class), any(OpsActor.class))).thenAnswer(inv -> {
            insideCopy[0] = second.tick(); // the other copy ticks while this one holds the day
            return new MatchUseCase.RunResult(closedRun, true);
        });
        service().tick();
        assertThat(insideCopy[0]).isZero();
        verify(match, times(1)).run(anyString(), any(), any());
        service().tick();
        second.tick();
        verify(match, times(1)).run(anyString(), any(), any());
    }

    /** A copy that died holding the day does not block it for ever: after the lease another copy takes it. */
    @Test
    void aDayOwnedByACopyThatDiedIsTakenOverAfterTheLease() {
        service().tick();
        clock.now = sg("2026-12-28T06:00:00");
        store.ensure(BANK, DEC27, sg("2026-12-28T06:00:00"), clock.now);
        store.claim(BANK, clock.now, Duration.ofMinutes(10)); // a copy took it and died
        service().tick();
        verify(match, never()).run(anyString(), any(), any());
        clock.now = sg("2026-12-28T06:11:00");
        service().tick();
        verify(match, times(1)).run(eq(BANK), eq(DEC27), any());
    }

    /** An operator matched the day by hand before 06:00: the timer does not match it again. */
    @Test
    void aDayAnOperatorAlreadyMatchedIsLeftAlone() {
        service().tick();
        when(match.runs(eq(BANK), eq(DEC27), any(), anyInt())).thenReturn(new Paged<>(List.of(closedRun), null));
        clock.now = sg("2026-12-28T06:00:00");
        service().tick();
        verify(match, never()).run(anyString(), any(), any());
        assertThat(store.rows.get(DEC27).state).isEqualTo("DONE");
    }

    /** A run made while the day was still open (an operator at 17:00 on the day, or the demo seed) is not the day's match: the timer still matches it. */
    @Test
    void aRunMadeWhileTheDayWasOpenDoesNotEndTheDay() {
        service().tick();
        MatchRun open = mock(MatchRun.class);
        when(open.runId()).thenReturn("mrn_open");
        when(open.dayStatus()).thenReturn("OPEN");
        when(match.runs(eq(BANK), eq(DEC27), any(), anyInt())).thenReturn(new Paged<>(List.of(open), null));
        clock.now = sg("2026-12-28T06:00:00");
        service().tick();
        verify(match, times(1)).run(eq(BANK), eq(DEC27), any());
        assertThat(store.rows.get(DEC27).state).isEqualTo("DONE");
    }

    /** Services back at 09:00 with the hub adapter not ready: the two hours of tries count from the first try, not from 06:00. */
    @Test
    void aCatchUpAfterDowntimeGetsItsFullTimeToTry() {
        service().tick();
        when(match.run(anyString(), any(LocalDate.class), any(OpsActor.class))).thenThrow(new IllegalStateException("hub adapter not ready"));
        clock.now = sg("2026-12-28T09:00:00");
        service().tick();
        assertThat(store.rows.get(DEC27).state).isEqualTo("PENDING");
        clock.now = sg("2026-12-28T10:30:00");
        service().tick();
        assertThat(store.rows.get(DEC27).state).isEqualTo("PENDING");
        clock.now = sg("2026-12-28T11:01:00");
        service().tick();
        assertThat(store.rows.get(DEC27).state).isEqualTo("GAVE_UP");
        assertThat(store.rows.get(DEC27).reason).contains("unexpected");
    }

    /** After five days down the two oldest days are not matched but are listed as days that did not run. */
    @Test
    void daysOlderThanTheCatchUpLimitAreListedAsNotRun() {
        clock.now = sg("2026-12-20T20:00:00");
        service().tick(); // the timer first sees the bank
        clock.now = sg("2026-12-26T07:00:00");
        service().tick();
        assertThat(store.rows.get(LocalDate.of(2026, 12, 20)).state).isEqualTo("GAVE_UP");
        assertThat(store.rows.get(LocalDate.of(2026, 12, 20)).reason).contains("catch-up");
        assertThat(store.rows.get(LocalDate.of(2026, 12, 25)).state).isEqualTo("DONE");
        verify(match, never()).run(eq(BANK), eq(LocalDate.of(2026, 12, 20)), any());
    }

    /** 06:00 is the bank's time: 22:00 UTC on 27 Dec in Singapore is 06:00 on 28 Dec, and 21:59 UTC is not. */
    @Test
    void theSetTimeIsInTheBanksTimeZoneNotUtc() {
        clock.now = Instant.parse("2026-12-27T20:00:00Z");
        service().tick();
        clock.now = Instant.parse("2026-12-27T21:59:00Z");
        service().tick();
        verify(match, never()).run(anyString(), any(), any());
        clock.now = Instant.parse("2026-12-27T22:00:00Z");
        service().tick();
        verify(match, times(1)).run(eq(BANK), eq(DEC27), any());
    }

    @Test
    void aBankThatSwitchedTheTimerOffIsNotMatched() {
        props = new MatchScheduleProperties(false, LocalTime.of(6, 0), 3, Duration.ofMinutes(15), Duration.ofHours(2), Duration.ofMinutes(10),
                Duration.ofMinutes(1));
        service().tick();
        clock.now = sg("2026-12-28T07:00:00");
        service().tick();
        verify(match, never()).run(anyString(), any(), any());
        assertThat(store.seen).isEmpty();
    }
}
