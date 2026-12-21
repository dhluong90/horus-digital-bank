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

    /**
     * The hub's lines of the previous revision of the same day. When that revision was a provisional close, a line that is new or whose class
     * changed since is a late item (a return after close): it is marked, and it is a mismatch when our side has not followed.
     */
    public record Prior(String dayStatus, Map<String, StatusClass> hubClassByEndToEnd) {

        boolean closed() {
            return "CLOSED_PROVISIONAL".equals(dayStatus);
        }
    }

    public static final String AMOUNT_DIFF = "AMOUNT_DIFF";
    public static final String LATE_ITEM = "LATE_ITEM";
    public static final String RETURNED_AFTER_CLOSE = "RETURNED_AFTER_CLOSE";
    public static final String CHANGED_AFTER_CLOSE = "CHANGED_AFTER_CLOSE";

    private MatchEngine() {
    }

    public static List<MatchItem> compare(List<Ours> ours, HubReport report, Duration oursOnlyGrace, Prior prior) {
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
            boolean sameStatus = mine == theirs && mine != StatusClass.UNKNOWN;
            boolean sameMoney = o.currency().equals(line.currency()) && o.amountMinor() == line.amountMinor();
            String late = late(prior, line.endToEndId(), theirs);
            String classification = !sameMoney ? AMOUNT_DIFF : late;
            StringBuilder detail = new StringBuilder();
            if (!sameStatus) {
                detail.append(mine == StatusClass.UNKNOWN
                        ? "The hub holds this order as " + line.hubStatus() + "; we do not know what became of it."
                        : "The hub holds this order as " + line.hubStatus() + " (" + theirs + "); we hold it as " + o.status() + " (" + mine + ").");
            }
            if (!sameMoney) {
                detail.append(detail.length() == 0 ? "" : " ").append("The hub holds ").append(line.currency()).append(' ')
                        .append(line.amountMinor()).append(" minor units; we hold ").append(o.currency()).append(' ').append(o.amountMinor()).append('.');
            }
            if (late != null) {
                detail.append(detail.length() == 0 ? "" : " ").append(lateText(late));
            }
            items.add(new MatchItem(Ulid.prefixed("mit"), sameStatus && sameMoney ? MatchOutcome.MATCHED : MatchOutcome.MISMATCH, o.paymentId(),
                    o.endToEndId(), line.hubReference(), o.status(), mine, line.hubStatus(), theirs, o.currency(), o.amountMinor(), line.currency(),
                    line.amountMinor(), line.statusAt(), classification, detail.length() == 0 ? null : detail.toString(), null, null));
        }
        for (HubReport.Line l : report.lines()) {
            if (!ourE2e.contains(l.endToEndId())) {
                StatusClass theirs = StatusClass.ofHub(l.hubStatus());
                String late = late(prior, l.endToEndId(), theirs);
                items.add(new MatchItem(Ulid.prefixed("mit"), MatchOutcome.HUB_ONLY, null, l.endToEndId(), l.hubReference(), null, null,
                        l.hubStatus(), theirs, l.currency(), l.amountMinor(), l.currency(), l.amountMinor(), l.statusAt(), late,
                        (l.submissionSeen() ? "The hub holds an order we have no record of."
                                : "The hub holds an order our payment-hub link never forwarded.") + (late == null ? "" : " " + lateText(late)),
                        null, null));
            }
        }
        return items;
    }

    /** The mark of a line that is new or changed class since a provisional close; null when there is nothing to mark. */
    private static String late(Prior prior, String endToEndId, StatusClass now) {
        if (prior == null || !prior.closed()) {
            return null;
        }
        StatusClass before = prior.hubClassByEndToEnd().get(endToEndId);
        if (before == null) {
            return LATE_ITEM;
        }
        if (before == now) {
            return null;
        }
        return now == StatusClass.RETURNED ? RETURNED_AFTER_CLOSE : CHANGED_AFTER_CLOSE;
    }

    private static String lateText(String late) {
        return switch (late) {
            case LATE_ITEM -> "The hub added this line after it closed the day provisionally.";
            case RETURNED_AFTER_CLOSE -> "The hub returned this order after it closed the day provisionally.";
            default -> "The hub changed this order after it closed the day provisionally.";
        };
    }

    private static MatchItem oursOnly(Ours o, StatusClass mine, HubReport report, String aclClass, Duration grace) {
        String classification = aclClass != null ? aclClass : classify(o.submittedAt(), report, grace);
        String detail = switch (classification) {
            case "IN_FLIGHT" -> "Sent a moment before the report; the hub may not list it yet.";
            case "ROLLS_TO_NEXT_DAY" -> "Sent just before the cut-off; the hub may report it under the next day.";
            default -> "We handed this order to the hub and its report does not list it. Ask the hub for its status.";
        };
        return new MatchItem(Ulid.prefixed("mit"), MatchOutcome.OURS_ONLY, o.paymentId(), o.endToEndId(), o.hubReference(), o.status(), mine, null,
                null, o.currency(), o.amountMinor(), null, null, null, classification, detail, null, null);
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

    /** Our totals less the hub's, per class and currency (signed): what has to be explained by the lines. */
    public static Map<StatusClass, HubReport.ClassTotal> difference(Map<StatusClass, HubReport.ClassTotal> ours, Map<StatusClass, HubReport.ClassTotal> hub) {
        Map<StatusClass, HubReport.ClassTotal> out = new EnumMap<>(StatusClass.class);
        for (StatusClass c : StatusClass.values()) {
            out.put(c, minus(ours.get(c), hub.get(c)));
        }
        return out;
    }

    /** True when every class has no difference in count or in money. */
    public static boolean isZero(Map<StatusClass, HubReport.ClassTotal> d) {
        return d.values().stream().allMatch(t -> t.count() == 0 && nonZero(t).isEmpty());
    }

    /**
     * True when the difference between our totals and the hub's declared totals is accounted for by the lines that did not match: take
     * out the ours-side of every line that is not a match and the hub-side of the same lines, and nothing is left. What is left is a
     * hub control total that does not agree with the hub's own lines (a lost page), or an order we count that no line carries.
     */
    public static boolean explained(Map<StatusClass, HubReport.ClassTotal> ours, Map<StatusClass, HubReport.ClassTotal> hubDeclared,
                                    List<MatchItem> items) {
        Map<StatusClass, long[]> counts = new EnumMap<>(StatusClass.class);
        Map<StatusClass, Map<String, Long>> sums = new EnumMap<>(StatusClass.class);
        for (MatchItem i : items) {
            if (i.outcome() == MatchOutcome.MATCHED) {
                continue;
            }
            if (i.outcome() != MatchOutcome.HUB_ONLY) {
                add(counts, sums, i.ourClass(), i.currency(), i.amountMinor(), 1);
            }
            if (i.outcome() != MatchOutcome.OURS_ONLY) {
                add(counts, sums, i.hubClass(), i.hubCurrency(), i.hubAmountMinor() == null ? 0 : i.hubAmountMinor(), -1);
            }
        }
        Map<StatusClass, HubReport.ClassTotal> accounted = new EnumMap<>(StatusClass.class);
        for (StatusClass c : StatusClass.values()) {
            accounted.put(c, new HubReport.ClassTotal(counts.getOrDefault(c, new long[1])[0], sums.getOrDefault(c, Map.of())));
        }
        return isZero(difference(difference(ours, hubDeclared), accounted));
    }

    private static void add(Map<StatusClass, long[]> counts, Map<StatusClass, Map<String, Long>> sums, StatusClass c, String ccy, long minor, int sign) {
        counts.computeIfAbsent(c, k -> new long[1])[0] += sign;
        sums.computeIfAbsent(c, k -> new HashMap<>()).merge(ccy, sign * minor, Long::sum);
    }

    private static HubReport.ClassTotal minus(HubReport.ClassTotal a, HubReport.ClassTotal b) {
        Map<String, Long> m = new HashMap<>();
        if (a != null) {
            a.minorByCurrency().forEach((k, v) -> m.merge(k, v, Long::sum));
        }
        if (b != null) {
            b.minorByCurrency().forEach((k, v) -> m.merge(k, -v, Long::sum));
        }
        return new HubReport.ClassTotal((a == null ? 0 : a.count()) - (b == null ? 0 : b.count()), m);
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
