package com.horus.bap.paymenthubacl.application.service;

import com.horus.bap.commons.money.Money;
import com.horus.bap.commons.web.ProblemBody;
import com.horus.bap.commons.web.ProblemException;
import com.horus.bap.paymenthubacl.application.port.in.OrderReportUseCase;
import com.horus.bap.paymenthubacl.application.port.out.MessageLog;
import com.horus.bap.paymenthubacl.application.port.out.PaymentHubBackend;
import com.horus.bap.paymenthubacl.application.port.out.PaymentHubBackend.HubTimeout;
import com.horus.bap.paymenthubacl.application.port.out.PaymentHubBackend.HubUnavailable;
import com.horus.bap.paymenthubacl.application.port.out.PaymentHubBackend.OrderReportData;
import com.horus.bap.paymenthubacl.application.port.out.PaymentHubBackend.ReportedOrder;
import com.horus.bap.paymenthubacl.domain.model.ReasonCodes;
import com.horus.bap.paymenthubacl.domain.model.ServiceLevel;
import java.nio.charset.StandardCharsets;
import java.security.SecureRandom;
import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.time.LocalDate;
import java.util.ArrayList;
import java.util.Base64;
import java.util.Comparator;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.ConcurrentHashMap;

/**
 * The daily order report (#351). The snapshot is taken once, when the first page is read, and the later pages come from it
 * even if the hub's orders change meanwhile. It lives an absolute time from its creation, which use does not extend, in memory
 * only and never in a log. At most {@value #MAX_OPEN_PER_DATE} snapshots per tenant and business date are open; the same
 * tenant, date, service level and caller reuse the open one. No transaction is open while a page is read, and a failed hub
 * call ends the run: a partial report is never taken for a complete one.
 */
public final class OrderReportService implements OrderReportUseCase {

    static final int MAX_OPEN_PER_DATE = 2;
    private static final SecureRandom RANDOM = new SecureRandom();

    private final PaymentHubBackend backend;
    private final MessageLog log;
    private final Clock clock;
    private final Duration lifetime;
    private final Map<String, Snapshot> snapshots = new ConcurrentHashMap<>();
    /** Snapshots being taken, which count against the cap so two concurrent first pages cannot open a third. */
    private final Set<Key> pending = new java.util.HashSet<>();

    public OrderReportService(PaymentHubBackend backend, MessageLog log, Clock clock, Duration lifetime) {
        if (lifetime.compareTo(Duration.ofMinutes(1)) < 0 || lifetime.compareTo(Duration.ofMinutes(30)) > 0) {
            throw new IllegalArgumentException("the snapshot lifetime is 1 to 30 minutes");
        }
        this.backend = backend;
        this.log = log;
        this.clock = clock;
        this.lifetime = lifetime;
    }

    private record Key(String tenantId, LocalDate businessDate, ServiceLevel serviceLevel, String callerId) {
    }

    private record Snapshot(String id, Key key, Instant expiresAt, Instant generatedAt, boolean closed, List<ReportedOrder> orders,
                            ControlTotals totals) {
    }

    @Override
    public ReportPage page(String tenantId, String callerId, LocalDate businessDate, ServiceLevel serviceLevel, String cursor, int limit) {
        if (limit < 1 || limit > 500) {
            throw badRequest("limit", "must be 1 to 500");
        }
        Instant now = clock.instant();
        snapshots.values().removeIf(s -> !now.isBefore(s.expiresAt()));
        Key key = new Key(tenantId, businessDate, serviceLevel, callerId);
        if (cursor == null) {
            return read(open(key, now), 0, limit);
        }
        String[] parts = decode(cursor);
        Snapshot snapshot = snapshots.get(parts[0]);
        if (snapshot == null) {
            throw new ProblemException(410, "REPORT_SNAPSHOT_EXPIRED", "Report snapshot expired",
                    "The snapshot of this cursor has expired. Start again without a cursor.");
        }
        if (!snapshot.key().equals(key)) {
            throw badRequestCursor(); // another tenant, date, service level or caller: never data
        }
        return read(snapshot, offset(parts[1], snapshot.orders().size()), limit);
    }

    private Snapshot open(Key key, Instant now) {
        synchronized (this) {
            for (Snapshot s : snapshots.values()) {
                if (s.key().equals(key)) {
                    return s;
                }
            }
            long openForDate = snapshots.values().stream().map(Snapshot::key).filter(k -> sameDate(k, key)).count()
                    + pending.stream().filter(k -> sameDate(k, key)).count();
            if (openForDate >= MAX_OPEN_PER_DATE) {
                Instant first = snapshots.values().stream().filter(s -> sameDate(s.key(), key)).map(Snapshot::expiresAt)
                        .min(Comparator.naturalOrder()).orElse(now.plusSeconds(1));
                throw new SnapshotLimit(Math.max(1, Duration.between(now, first).toSeconds()));
            }
            pending.add(key); // the lock is not held while the hub is called
        }
        try {
            OrderReportData data;
            try {
                data = backend.orderReport(key.tenantId(), key.businessDate(), key.serviceLevel())
                        .orElseThrow(() -> ProblemException.unprocessable("CAPABILITY_NOT_SUPPORTED", "Capability not supported",
                                "This hub gives no daily order report; reconcile by status query."));
            } catch (HubUnavailable e) {
                throw ProblemException.unavailable("HUB_UNAVAILABLE", "The hub is not reachable; no report was taken.");
            } catch (HubTimeout e) {
                throw new ProblemException(504, "HUB_TIMEOUT", "Hub timeout", "The hub did not answer the report in time.");
            }
            if (key.businessDate().isAfter(data.hubBusinessDate())) {
                throw badRequest("businessDate", "must not be in the future");
            }
            List<ReportedOrder> sorted = data.orders().stream().sorted(Comparator.comparing(ReportedOrder::hubReference)).toList();
            Snapshot created = new Snapshot(newId(), key, now.plus(lifetime), data.generatedAt(), data.closed(), sorted, totals(sorted));
            synchronized (this) {
                snapshots.put(created.id(), created);
            }
            return created;
        } finally {
            synchronized (this) {
                pending.remove(key);
            }
        }
    }

    private static boolean sameDate(Key a, Key b) {
        return a.tenantId().equals(b.tenantId()) && a.businessDate().equals(b.businessDate());
    }

    private ReportPage read(Snapshot s, int offset, int limit) {
        int end = Math.min(s.orders().size(), offset + limit);
        List<ReportedOrder> slice = s.orders().subList(offset, end);
        Set<String> seen = log.knownEndToEndIds(s.key().tenantId(), slice.stream().map(ReportedOrder::endToEndId).toList());
        List<ReportOrder> data = new ArrayList<>(slice.size());
        for (ReportedOrder o : slice) {
            data.add(new ReportOrder(o.endToEndId(), o.uetr(), o.hubReference(), o.status(), ReasonCodes.canonical(o.isoReasonCode()),
                    o.isoReasonCode(), o.amount(), o.serviceLevel(), seen.contains(o.endToEndId()), o.settlementCycle(), o.statusAt()));
        }
        boolean hasNext = end < s.orders().size();
        return new ReportPage(s.key().businessDate(), s.id(), s.expiresAt(), s.totals(), s.closed(), s.generatedAt(), data,
                hasNext ? encode(s.id(), end) : null, hasNext);
    }

    private static ControlTotals totals(List<ReportedOrder> orders) {
        Map<String, Long> sums = new LinkedHashMap<>();
        for (ReportedOrder o : orders) {
            sums.merge(o.amount().currency().getCurrencyCode(), o.amount().minorUnits(), Long::sum);
        }
        List<Money> amounts = new ArrayList<>();
        sums.forEach((currency, minor) -> amounts.add(Money.ofMinor(currency, minor)));
        return new ControlTotals(orders.size(), amounts);
    }

    private static String newId() {
        byte[] bytes = new byte[24]; // 192 bits
        RANDOM.nextBytes(bytes);
        return Base64.getUrlEncoder().withoutPadding().encodeToString(bytes);
    }

    private static String encode(String snapshotId, int offset) {
        return Base64.getUrlEncoder().withoutPadding().encodeToString((snapshotId + "|" + offset).getBytes(StandardCharsets.UTF_8));
    }

    private static String[] decode(String cursor) {
        try {
            String[] parts = new String(Base64.getUrlDecoder().decode(cursor), StandardCharsets.UTF_8).split("\\|", 2);
            if (parts.length == 2) {
                return parts;
            }
        } catch (IllegalArgumentException e) {
            // falls through
        }
        throw badRequestCursor();
    }

    private static int offset(String text, int size) {
        try {
            int offset = Integer.parseInt(text);
            if (offset >= 0 && offset <= size) {
                return offset;
            }
        } catch (NumberFormatException e) {
            // falls through
        }
        throw badRequestCursor();
    }

    private static ProblemException badRequestCursor() {
        return ProblemException.validation("cursor", "is not a cursor of this report");
    }

    private static ProblemException badRequest(String field, String message) {
        return new ProblemException(400, "VALIDATION_FAILED", "Validation failed", "The request does not match the contract.",
                List.of(new ProblemBody.Violation(field, "INVALID", message)));
    }

    /** The tenant already has {@value #MAX_OPEN_PER_DATE} open snapshots for the date: {@code 429 REPORT_SNAPSHOT_LIMIT}. */
    public static final class SnapshotLimit extends ProblemException {
        private final long retryAfterSeconds;

        SnapshotLimit(long retryAfterSeconds) {
            super(429, "REPORT_SNAPSHOT_LIMIT", "Too many open report snapshots",
                    "Two snapshots for this business date are open. Use one of them, or retry when one has expired.");
            this.retryAfterSeconds = retryAfterSeconds;
        }

        public long retryAfterSeconds() {
            return retryAfterSeconds;
        }
    }
}
