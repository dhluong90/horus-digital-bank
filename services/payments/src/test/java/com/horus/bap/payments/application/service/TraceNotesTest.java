package com.horus.bap.payments.application.service;

import static org.assertj.core.api.Assertions.assertThat;

import com.horus.bap.payments.application.port.out.TraceStore.AuditRow;
import com.horus.bap.payments.domain.model.ops.OpsActor;
import com.horus.bap.payments.domain.model.ops.OpsRole;
import java.time.Instant;
import java.util.List;
import java.util.Set;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;
import org.junit.jupiter.params.provider.EnumSource;

/** Who reads which notes (D-158), for each kind of audit row as the trails store it. */
class TraceNotesTest {

    private static final TraceNotes VIEWER = TraceNotes.onScreen(person(OpsRole.VIEWER));
    private static final TraceNotes MASKED = TraceNotes.inFile(false);
    private static final TraceNotes UNMASKED = TraceNotes.inFile(true);

    private static OpsActor person(OpsRole role) {
        return new OpsActor("op-1", "Operator", Set.of(role));
    }

    private static AuditRow row(String source, String action, String detail) {
        return new AuditRow(source, action, "op-9", null, detail, Instant.parse("2026-12-22T08:05:00Z"));
    }

    @ParameterizedTest
    @CsvSource(delimiter = '|', textBlock = """
            repair        | APPROVED          | RESOLVE_SETTLED: Spoke to Mr Tan: agreed | RESOLVE_SETTLED: note recorded
            repair        | REJECTED          | Ask the hub again                        | note recorded
            repair        | PREPARED          | RAISE_MONEY_CASE Finance knows him       | note recorded
            repair        | SOMETHING_NEW     | Free words                               | note recorded
            callback-hold | RELEASED          | Customer confirmed by phone              | note recorded
            callback-hold | CANCELLED         | Customer did not know the payee          | note recorded
            ops           | EXPORTED_EVIDENCE | customer dispute 4471                    | note recorded
            another-trail | ANY               | Free words                               | note recorded
            """)
    void aNoteIsTextForAMakerACheckerAndAnUnmaskedFileOnly(String source, String action, String stored, String recorded) {
        AuditRow row = row(source, action, stored);
        assertThat(VIEWER.detail(row)).isEqualTo(recorded);
        assertThat(MASKED.detail(row)).isEqualTo(recorded);
        assertThat(TraceNotes.onScreen(person(OpsRole.MAKER)).detail(row)).isEqualTo(stored);
        assertThat(TraceNotes.onScreen(person(OpsRole.CHECKER)).detail(row)).isEqualTo(stored);
        assertThat(UNMASKED.detail(row)).isEqualTo(stored);
    }

    @ParameterizedTest
    @CsvSource(delimiter = '|', textBlock = """
            repair        | OPENED      | UNKNOWN_OUTCOME: OUTCOME_UNKNOWN
            repair        | CLAIMED     | lease until 2026-12-22T08:20:00Z
            repair        | HUB_CHECKED | hub says ACSC HUB-77
            repair        | PREPARED    | RELEASE NOT_RECEIVED_BY_HUB
            repair        | PREPARED    | RESOLVE_SETTLED
            repair        | APPROVED    | RESOLVE_SETTLED
            callback-hold | EXPIRED     | Customer not reached before the hold expired
            recall        | APPROVED    | note recorded
            """)
    void aFactIsTheSameForEveryone(String source, String action, String stored) {
        AuditRow row = row(source, action, stored);
        for (TraceNotes reader : new TraceNotes[] {VIEWER, TraceNotes.onScreen(person(OpsRole.MAKER)), MASKED, UNMASKED}) {
            assertThat(reader.detail(row)).isEqualTo(stored);
        }
    }

    @ParameterizedTest
    @EnumSource(value = OpsRole.class, names = {"MAKER", "CHECKER"})
    void theAssessmentOfAHoldIsOnTheScreenOfAMakerAndACheckerAndInNoFile(OpsRole role) {
        AuditRow held = row("callback-hold", "HELD", "score 82; NEW_PAYEE");
        assertThat(TraceNotes.onScreen(person(role)).detail(held)).isEqualTo("score 82; NEW_PAYEE");
        assertThat(VIEWER.detail(held)).isNull();
        assertThat(MASKED.detail(held)).isNull();
        assertThat(UNMASKED.detail(held)).isNull();
    }

    @ParameterizedTest
    @CsvSource({"SCREENING, false", "SCAM_SIGNALS, false", "SCAM_OUTCOME, false", "scam_outcome, false", "LIMITS, true", "ELIGIBILITY, true"})
    void theResultOfAnAssessmentStageIsOnTheScreenOfAMakerAndACheckerOnly(String stage, boolean forAll) {
        assertThat(TraceNotes.onScreen(person(OpsRole.MAKER)).showsResultOf(stage)).isTrue();
        assertThat(TraceNotes.onScreen(person(OpsRole.CHECKER)).showsResultOf(stage)).isTrue();
        assertThat(VIEWER.showsResultOf(stage)).isEqualTo(forAll);
        assertThat(MASKED.showsResultOf(stage)).isEqualTo(forAll);
        assertThat(UNMASKED.showsResultOf(stage)).isEqualTo(forAll);
    }

    @ParameterizedTest
    @CsvSource({"SCREENING, false", "SCAM_SIGNALS, false", "SCAM_OUTCOME, false", "STEP_UP, false", "LIMITS, true"})
    void theRuleOfAStepUpIsReadLikeAnAssessmentAndItsOutcomeByEveryone(String stage, boolean forAll) {
        assertThat(TraceNotes.onScreen(person(OpsRole.MAKER)).showsRuleOf(stage)).isTrue();
        assertThat(TraceNotes.onScreen(person(OpsRole.CHECKER)).showsRuleOf(stage)).isTrue();
        for (TraceNotes reader : List.of(VIEWER, MASKED, UNMASKED)) {
            assertThat(reader.showsRuleOf(stage)).isEqualTo(forAll);
            assertThat(reader.showsResultOf("STEP_UP")).isTrue();
        }
    }

    @Test
    void nothingIsRecordedWhereNobodyWroteANote() {
        assertThat(VIEWER.detail(row("callback-hold", "RELEASED", null))).isNull();
        assertThat(MASKED.detail(row("ops", "OPENED_TRACE", null))).isNull();
    }
}
