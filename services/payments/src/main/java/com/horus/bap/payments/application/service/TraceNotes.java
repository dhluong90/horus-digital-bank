package com.horus.bap.payments.application.service;

import com.horus.bap.payments.application.port.out.TraceStore.AuditRow;
import com.horus.bap.payments.domain.model.ops.OpsActor;
import com.horus.bap.payments.domain.model.ops.OpsRole;
import java.util.Locale;
import java.util.Set;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * Who reads which notes in a trace (D-158). The stored audit row never changes; this decides, each time a trace is built, what its reader
 * gets of the row's detail. A detail this class does not know counts as a note a person wrote.
 *
 * @param names      full customer names instead of masked ones
 * @param notes      the text a colleague wrote; otherwise {@link #RECORDED} stands in its place
 * @param assessment the assessment: what is stored when a call-back hold began, and the result of a screening or scam step
 */
record TraceNotes(boolean names, boolean notes, boolean assessment) {

    static final String RECORDED = "note recorded";

    /** The stages whose result belongs to the assessment, as the payment process names them. */
    private static final Set<String> ASSESSMENT_STAGES = Set.of("SCREENING", "SCAM_SIGNALS", "SCAM_OUTCOME");
    /** The stages whose rule and summary belong to the assessment too, while their outcome is for everyone. */
    private static final Set<String> ASSESSMENT_RULES = Set.of("STEP_UP");
    /** Details of the repair trail that the service writes itself. */
    private static final Set<String> REPAIR_FACTS = Set.of("OPENED", "SUPERSEDED", "CLAIMED", "LEASE_RELEASED", "LEASE_CLEARED_BY_CHECKER",
            "HUB_CHECKED", "HUB_RECHECKED");
    /** "ACTION" or "ACTION CODE", as a prepared repair stores it. */
    private static final Pattern PREPARED = Pattern.compile("[A-Z_]+( [A-Z0-9_]+)?");
    /** "ACTION" or "ACTION: note", as an approved repair stores it. */
    private static final Pattern APPROVED = Pattern.compile("([A-Z_]+)(:.*)?", Pattern.DOTALL);

    /** On the screen: a maker and a checker read everything, a viewer the facts. */
    static TraceNotes onScreen(OpsActor reader) {
        boolean works = reader.has(OpsRole.MAKER) || reader.has(OpsRole.CHECKER);
        return new TraceNotes(false, works, works);
    }

    /** In a file the file decides, not the person who exports it; no file carries the assessment. */
    static TraceNotes inFile(boolean unmasked) {
        return new TraceNotes(unmasked, unmasked, false);
    }

    /** Whether the reader gets the outcome of a rule step; the stage, rule set and version are for everyone. */
    boolean showsResultOf(String stage) {
        return assessment || !in(ASSESSMENT_STAGES, stage);
    }

    /** Whether the reader gets the rule and the summary of a rule step. */
    boolean showsRuleOf(String stage) {
        return showsResultOf(stage) && (assessment || !in(ASSESSMENT_RULES, stage));
    }

    private static boolean in(Set<String> stages, String stage) {
        return stage != null && stages.contains(stage.strip().toUpperCase(Locale.ROOT));
    }

    /** The detail this reader gets; null for none. */
    String detail(AuditRow row) {
        String text = row.detail();
        if (text == null || text.isBlank()) {
            return null;
        }
        return switch (row.source()) {
            // What the recall trail stores holds no text of a colleague, and the held-decision trail gives no reason to a trace.
            case "recall", "held-decision" -> text;
            case "callback-hold" -> switch (row.action()) {
                case "HELD" -> assessment ? text : null;
                case "EXPIRED" -> text;
                default -> note(text);
            };
            case "repair" -> repair(row.action(), text);
            default -> note(text);
        };
    }

    private String repair(String action, String text) {
        if (notes || REPAIR_FACTS.contains(action) || "PREPARED".equals(action) && PREPARED.matcher(text).matches()) {
            return text;
        }
        Matcher approved = APPROVED.matcher(text);
        if ("APPROVED".equals(action) && approved.matches()) {
            return approved.group(2) == null ? text : approved.group(1) + ": " + RECORDED;
        }
        return RECORDED;
    }

    private String note(String text) {
        return notes ? text : RECORDED;
    }
}
