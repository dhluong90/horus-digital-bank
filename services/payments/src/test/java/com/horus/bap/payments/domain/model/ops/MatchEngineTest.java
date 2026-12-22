package com.horus.bap.payments.domain.model.ops;

import static org.assertj.core.api.Assertions.assertThat;

import com.horus.bap.payments.domain.model.v2.HubStatus;
import java.time.Duration;
import java.time.Instant;
import java.time.LocalDate;
import java.util.List;
import java.util.Map;
import org.junit.jupiter.api.Test;

/**
 * The match of one business day (#330) with concrete payments: Tan Wei Ming's SGD 250.00 transfer, a hub line of SGD 2,500.00 against it,
 * the control totals of ours against the hub's, and a return after the hub closed the day provisionally.
 */
class MatchEngineTest {

    static final Instant T = Instant.parse("2026-12-15T09:00:00Z");
    static final String E2E = "E2E-250";

    private static MatchEngine.Ours ours(String status, String ccy, long minor) {
        return new MatchEngine.Ours("pmt_1", E2E, status, ccy, minor, T, "HUB-1");
    }

    private static HubReport.Line line(HubStatus s, String ccy, long minor) {
        return new HubReport.Line(E2E, null, "HUB-1", s, null, null, ccy, minor, "INSTANT", true, null, T);
    }

    private static HubReport report(List<HubReport.Line> lines, String dayStatus) {
        return new HubReport(LocalDate.parse("2026-12-15"), "snap", dayStatus, null, T, T.plusSeconds(60), lines.size(),
                MatchEngine.totalsOfLines(lines), lines, List.of(), 0);
    }

    @Test
    void sameStatusButTwoThousandFiveHundredAtTheHubAgainstTwoFiftyOfOursIsAMismatch() {
        List<MatchItem> items = MatchEngine.compare(List.of(ours("SETTLED", "SGD", 25000)),
                report(List.of(line(HubStatus.ACSC, "SGD", 250000)), "OPEN"), Duration.ofMinutes(5), null);
        assertThat(items).hasSize(1);
        MatchItem i = items.get(0);
        assertThat(i.outcome()).isEqualTo(MatchOutcome.MISMATCH);
        assertThat(i.classification()).isEqualTo(MatchEngine.AMOUNT_DIFF);
        assertThat(i.amountMinor()).isEqualTo(25000);
        assertThat(i.hubAmountMinor()).isEqualTo(250000);
        assertThat(i.needsWork()).isTrue();
    }

    @Test
    void aDifferentCurrencyAtTheHubIsAMismatchToo() {
        List<MatchItem> items = MatchEngine.compare(List.of(ours("SETTLED", "SGD", 25000)),
                report(List.of(line(HubStatus.ACSC, "USD", 25000)), "OPEN"), Duration.ofMinutes(5), null);
        assertThat(items.get(0).outcome()).isEqualTo(MatchOutcome.MISMATCH);
        assertThat(items.get(0).classification()).isEqualTo(MatchEngine.AMOUNT_DIFF);
    }

    @Test
    void sameStatusSameAmountMatches() {
        List<MatchItem> items = MatchEngine.compare(List.of(ours("SETTLED", "SGD", 25000)),
                report(List.of(line(HubStatus.ACSC, "SGD", 25000)), "OPEN"), Duration.ofMinutes(5), null);
        assertThat(items.get(0).outcome()).isEqualTo(MatchOutcome.MATCHED);
        assertThat(items.get(0).classification()).isNull();
    }

    @Test
    void ourTotalsAreTiedToTheHubsNotTheHubsToItself() {
        // We hold the order as UNKNOWN (SGD 250.00); the hub's report, which agrees with its own lines, says settled.
        var o = List.of(ours("UNKNOWN", "SGD", 25000));
        HubReport r = report(List.of(line(HubStatus.ACSC, "SGD", 25000)), "OPEN");
        var difference = MatchEngine.difference(MatchEngine.totalsOf(o), r.totals());
        assertThat(MatchEngine.isZero(difference)).isFalse();
        assertThat(difference.get(StatusClass.SETTLED).count()).isEqualTo(-1);
        assertThat(difference.get(StatusClass.SETTLED).minorByCurrency()).containsEntry("SGD", -25000L);
        assertThat(difference.get(StatusClass.UNKNOWN).count()).isEqualTo(1);
        // The mismatch line explains the whole difference: nothing is left over.
        List<MatchItem> items = MatchEngine.compare(o, r, Duration.ofMinutes(5), null);
        assertThat(MatchEngine.explained(MatchEngine.totalsOf(o), r.totals(), items)).isTrue();
    }

    @Test
    void aHubControlTotalThatItsOwnLinesDoNotCarryIsNotExplained() {
        var o = List.of(ours("SETTLED", "SGD", 25000));
        HubReport honest = report(List.of(line(HubStatus.ACSC, "SGD", 25000)), "OPEN");
        // The hub declares SGD 330.00 settled but only the SGD 250.00 line arrived: a lost page.
        HubReport lost = new HubReport(honest.businessDate(), "snap", "OPEN", null, T, T, 2,
                Map.of(StatusClass.SETTLED, new HubReport.ClassTotal(2, Map.of("SGD", 33000L))), honest.lines(), List.of(), 0);
        List<MatchItem> items = MatchEngine.compare(o, lost, Duration.ofMinutes(5), null);
        assertThat(MatchEngine.explained(MatchEngine.totalsOf(o), lost.totals(), items)).isFalse();
    }

    @Test
    void anOrderInFlightOnOurSideOnlyIsExplainedByItsLine() {
        var o = List.of(new MatchEngine.Ours("pmt_2", "E2E-2", "SENT", "SGD", 12000, T.plusSeconds(3590), null));
        HubReport r = new HubReport(LocalDate.parse("2026-12-15"), "snap", "OPEN", null, T, T.plusSeconds(3600), 0,
                MatchEngine.totalsOfLines(List.of()), List.of(), List.of(), 0);
        List<MatchItem> items = MatchEngine.compare(o, r, Duration.ofMinutes(5), null);
        assertThat(items.get(0).outcome()).isEqualTo(MatchOutcome.OURS_ONLY);
        assertThat(MatchEngine.isZero(MatchEngine.difference(MatchEngine.totalsOf(o), r.totals()))).isFalse();
        assertThat(MatchEngine.explained(MatchEngine.totalsOf(o), r.totals(), items)).isTrue();
    }

    @Test
    void aReturnAfterAProvisionalCloseIsMarkedAndIsAMismatchUntilWeFollow() {
        var prior = new MatchEngine.Prior("CLOSED_PROVISIONAL", Map.of(E2E, StatusClass.SETTLED));
        List<MatchItem> items = MatchEngine.compare(List.of(ours("SETTLED", "SGD", 25000)),
                report(List.of(line(HubStatus.RETURNED, "SGD", 25000)), "CLOSED_PROVISIONAL"), Duration.ofMinutes(5), prior);
        MatchItem i = items.get(0);
        assertThat(i.outcome()).isEqualTo(MatchOutcome.MISMATCH);
        assertThat(i.classification()).isEqualTo(MatchEngine.RETURNED_AFTER_CLOSE);
        assertThat(i.needsWork()).isTrue();
        // Once our side has followed, the line matches and keeps its mark so the revision shows what changed.
        List<MatchItem> followed = MatchEngine.compare(List.of(ours("RETURNED", "SGD", 25000)),
                report(List.of(line(HubStatus.RETURNED, "SGD", 25000)), "CLOSED_PROVISIONAL"), Duration.ofMinutes(5), prior);
        assertThat(followed.get(0).outcome()).isEqualTo(MatchOutcome.MATCHED);
        assertThat(followed.get(0).classification()).isEqualTo(MatchEngine.RETURNED_AFTER_CLOSE);
    }

    @Test
    void aLineTheHubAddsAfterTheCloseIsALateItemAndAnOpenDayMarksNothing() {
        var closed = new MatchEngine.Prior("CLOSED_PROVISIONAL", Map.of());
        List<MatchItem> late = MatchEngine.compare(List.of(), report(List.of(line(HubStatus.ACSC, "SGD", 25000)), "CLOSED_PROVISIONAL"),
                Duration.ofMinutes(5), closed);
        assertThat(late.get(0).outcome()).isEqualTo(MatchOutcome.HUB_ONLY);
        assertThat(late.get(0).classification()).isEqualTo(MatchEngine.LATE_ITEM);
        var open = new MatchEngine.Prior("OPEN", Map.of());
        List<MatchItem> notLate = MatchEngine.compare(List.of(), report(List.of(line(HubStatus.ACSC, "SGD", 25000)), "OPEN"),
                Duration.ofMinutes(5), open);
        assertThat(notLate.get(0).classification()).isNull();
    }
}
