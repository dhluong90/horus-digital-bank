package com.horus.bap.payments.domain.model.ops;

import com.horus.bap.commons.web.Ulid;
import java.time.Duration;
import java.time.Instant;
import java.util.ArrayList;
import java.util.EnumMap;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;

/**
 * Compares our orders of one business day with the hub's report (#330). Pure: it reads two lists and returns the lines; it never
 * changes an order. The hub's status is the evidence of record (D-126); an order we hold as UNKNOWN is a mismatch whatever the hub says,
 * because we cannot tell the customer what happened.
 */
public final class MatchEngine {

    /** An order of ours handed to the hub in the day. */
    public record Ours(String paymentId, String endToEndId, String status, String currency, long amountMinor, Instant submittedAt,
                       String hubReference) {
    }

    private MatchEngine() {
    }

    public static List<MatchItem> compare(List<Ours> ours, HubReport report, Duration oursOnlyGrace) {
        Map<String, HubReport.Line> hubByE2e = new HashMap<>();
        for (HubReport.Line l : report.lines()) {
            hubByE2e.put(l.endToEndId(), l);
        }
        Map<String, String> acl = new HashMap<>();
        for (HubReport.OursOnly o : report.oursOnly()) {
            acl.put(o.endToEndId(), o.classification());
        }
        List<MatchItem> items = new ArrayList<>();
        Set<String> ourE2e = new HashSet<>();
        for (Ours o : ours) {
            ourE2e.add(o.endToEndId());
            StatusClass mine = StatusClass.ofOurs(o.status());
            HubReport.Line line = hubByE2e.get(o.endToEndId());
            if (line == null) {
                items.add(oursOnly(o, mine, report, acl.get(o.endToEndId()), oursOnlyGrace));
                continue;
            }
            StatusClass theirs = StatusClass.ofHub(line.hubStatus());
            boolean agree = mine == theirs && mine != StatusClass.UNKNOWN;
            String detail = agree ? null : mine == StatusClass.UNKNOWN
                    ? "The hub holds this order as " + line.hubStatus() + "; we do not know what became of it."
                    : "The hub holds this order as " + line.hubStatus() + " (" + theirs + "); we hold it as " + o.status() + " (" + mine + ").";
            items.add(new MatchItem(Ulid.prefixed("mit"), agree ? MatchOutcome.MATCHED : MatchOutcome.MISMATCH, o.paymentId(), o.endToEndId(),
                    line.hubReference(), o.status(), mine, line.hubStatus(), theirs, o.currency(), o.amountMinor(), line.statusAt(), null,
                    detail, null, null));
        }
        for (HubReport.Line l : report.lines()) {
            if (!ourE2e.contains(l.endToEndId())) {
                items.add(new MatchItem(Ulid.prefixed("mit"), MatchOutcome.HUB_ONLY, null, l.endToEndId(), l.hubReference(), null, null,
                        l.hubStatus(), StatusClass.ofHub(l.hubStatus()), l.currency(), l.amountMinor(), l.statusAt(), null,
                        l.submissionSeen() ? "The hub holds an order we have no record of."
                                : "The hub holds an order our payment-hub link never forwarded.", null, null));
            }
        }
        return items;
    }

    private static MatchItem oursOnly(Ours o, StatusClass mine, HubReport report, String aclClass, Duration grace) {
        String classification = aclClass != null ? aclClass : classify(o.submittedAt(), report, grace);
        String detail = switch (classification) {
            case "IN_FLIGHT" -> "Sent a moment before the report; the hub may not list it yet.";
            case "ROLLS_TO_NEXT_DAY" -> "Sent just before the cut-off; the hub may report it under the next day.";
            default -> "We handed this order to the hub and its report does not list it. Ask the hub for its status.";
        };
        return new MatchItem(Ulid.prefixed("mit"), MatchOutcome.OURS_ONLY, o.paymentId(), o.endToEndId(), o.hubReference(), o.status(), mine, null,
                null, o.currency(), o.amountMinor(), null, classification, detail, null, null);
    }

    static String classify(Instant sentAt, HubReport report, Duration grace) {
        if (report.cutOffAt() != null && sentAt != null && sentAt.isAfter(report.cutOffAt().minus(grace))) {
            return "ROLLS_TO_NEXT_DAY";
        }
        if (report.generatedAt() != null && sentAt != null && sentAt.isAfter(report.generatedAt().minus(grace))) {
            return "IN_FLIGHT";
        }
        return MatchItem.EXCEPTION;
    }

    /** Our totals by status class and currency, over the orders that both sides should hold. */
    public static Map<StatusClass, HubReport.ClassTotal> totalsOf(List<Ours> ours) {
        Map<StatusClass, long[]> counts = new EnumMap<>(StatusClass.class);
        Map<StatusClass, Map<String, Long>> sums = new EnumMap<>(StatusClass.class);
        for (Ours o : ours) {
            StatusClass c = StatusClass.ofOurs(o.status());
            counts.computeIfAbsent(c, k -> new long[1])[0]++;
            sums.computeIfAbsent(c, k -> new HashMap<>()).merge(o.currency(), o.amountMinor(), Long::sum);
        }
        Map<StatusClass, HubReport.ClassTotal> out = new EnumMap<>(StatusClass.class);
        for (StatusClass c : StatusClass.values()) {
            out.put(c, new HubReport.ClassTotal(counts.getOrDefault(c, new long[1])[0], sums.getOrDefault(c, Map.of())));
        }
        return out;
    }

    /** Totals of the report's own lines, to check the hub's control totals against what arrived (a lost page shows as a difference). */
    public static Map<StatusClass, HubReport.ClassTotal> totalsOfLines(List<HubReport.Line> lines) {
        Map<StatusClass, long[]> counts = new EnumMap<>(StatusClass.class);
        Map<StatusClass, Map<String, Long>> sums = new EnumMap<>(StatusClass.class);
        for (HubReport.Line l : lines) {
            StatusClass c = StatusClass.ofHub(l.hubStatus());
            counts.computeIfAbsent(c, k -> new long[1])[0]++;
            sums.computeIfAbsent(c, k -> new HashMap<>()).merge(l.currency(), l.amountMinor(), Long::sum);
        }
        Map<StatusClass, HubReport.ClassTotal> out = new EnumMap<>(StatusClass.class);
        for (StatusClass c : StatusClass.values()) {
            out.put(c, new HubReport.ClassTotal(counts.getOrDefault(c, new long[1])[0], sums.getOrDefault(c, Map.of())));
        }
        return out;
    }

    /** The two sets of totals are equal for the four hub classes (UNKNOWN is ours alone and is not compared). */
    public static boolean tie(Map<StatusClass, HubReport.ClassTotal> a, Map<StatusClass, HubReport.ClassTotal> b) {
        for (StatusClass c : StatusClass.values()) {
            if (c == StatusClass.UNKNOWN) {
                continue;
            }
            HubReport.ClassTotal x = a.get(c);
            HubReport.ClassTotal y = b.get(c);
            long xc = x == null ? 0 : x.count();
            long yc = y == null ? 0 : y.count();
            Map<String, Long> xs = nonZero(x);
            Map<String, Long> ys = nonZero(y);
            if (xc != yc || !xs.equals(ys)) {
                return false;
            }
        }
        return true;
    }

    private static Map<String, Long> nonZero(HubReport.ClassTotal t) {
        Map<String, Long> m = new HashMap<>();
        if (t != null) {
            t.minorByCurrency().forEach((k, v) -> {
                if (v != 0) {
                    m.put(k, v);
                }
            });
        }
        return m;
    }
}
