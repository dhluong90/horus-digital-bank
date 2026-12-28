package com.horus.bap.payments.application.service;

import com.horus.bap.commons.web.ProblemException;
import com.horus.bap.payments.application.port.in.ActivityUseCase;
import com.horus.bap.payments.application.port.in.RecallUseCase;
import com.horus.bap.payments.application.port.out.CoreEntries;
import com.horus.bap.payments.application.port.out.CoreEntries.Entry;
import com.horus.bap.payments.application.port.out.OrderReferences;
import com.horus.bap.payments.application.port.out.OrderReferences.Brief;
import com.horus.bap.payments.application.port.out.OrderReferences.NotSent;
import com.horus.bap.payments.application.port.out.OrderReferences.Position;
import com.horus.bap.payments.application.port.out.OrderV2Store;
import com.horus.bap.payments.application.port.out.RecallStore;
import com.horus.bap.payments.config.M4Properties;
import com.horus.bap.payments.domain.model.v2.PaymentOrderV2;
import java.time.Clock;
import java.time.Instant;
import java.time.LocalDate;
import java.time.ZoneId;
import java.time.temporal.ChronoUnit;
import java.util.ArrayList;
import java.util.HashSet;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Optional;
import java.util.Set;
import java.util.stream.Stream;

/**
 * Activity and receipts (#322). Entries are read from the core for every call and never kept (DB-Q-08); our orders are joined in
 * where the core's reference is the order's hub reference, or the reference of its return. One account at a time (D-118), 20 a page
 * and 12 months back by default (D-116). The payer's note is returned only by {@link #entry}, for the owner's detail screen (D-115).
 */
public class ActivityService implements ActivityUseCase {

    private final CoreEntries core;
    private final OrderReferences references;
    private final OrderV2Store orders;
    private final MaskedPayees payees;
    private final RecallStore recalls;
    private final RecallUseCase recallUseCase;
    private final Clock clock;
    private final ZoneId zone;
    private final M4Properties.Activity props;

    public ActivityService(CoreEntries core, OrderReferences references, OrderV2Store orders, MaskedPayees payees, RecallStore recalls,
                           RecallUseCase recallUseCase, Clock clock, ZoneId zone, M4Properties.Activity props) {
        this.recallUseCase = recallUseCase;
        this.core = core;
        this.references = references;
        this.orders = orders;
        this.payees = payees;
        this.recalls = recalls;
        this.clock = clock;
        this.zone = zone;
        this.props = props;
    }

    @Override
    public Page activity(String tenantId, String partyId, String accountId, String cursor, Integer limit) {
        int n = limit == null ? props.pageSize() : Math.max(1, Math.min(limit, props.maxPageSize()));
        LocalDate from = LocalDate.now(clock.withZone(zone)).minusMonths(props.lookbackMonths());
        ActivityCursor at = ActivityCursor.parse(cursor);
        CoreEntries.Page page = at.coreDone() ? new CoreEntries.Page(List.of(), null, false, null)
                : core.list(tenantId, partyId, accountId, from, null, at.core(), n)
                .orElseThrow(() -> ProblemException.notFound("ACCOUNT_NOT_FOUND", "Account " + accountId + " not found."));
        Set<String> refs = new LinkedHashSet<>();
        page.data().forEach(e -> {
            if (e.reference() != null) {
                refs.add(e.reference());
            }
        });
        Map<String, Brief> joined = references.byReference(tenantId, partyId, refs);
        List<Brief> inProgress = cursor == null && props.inProgress() > 0
                ? references.inProgress(tenantId, partyId, accountId, props.inProgress()) : List.of();
        Between between = between(tenantId, partyId, accountId, at, page, from.atStartOfDay(zone).toInstant(), n);
        Map<String, String> names = payees.asConfirmed(tenantId, Stream.of(joined.values().stream(), inProgress.stream(),
                between.payments().stream().map(NotSent::payment)).flatMap(s -> s).map(Brief::paymentId).distinct().toList());
        List<Item> items = new ArrayList<>();
        for (Entry e : page.data()) {
            Brief b = e.reference() == null ? null : joined.get(e.reference());
            items.add(item(e, b == null ? null : b.withPayee(names.get(b.paymentId()))));
        }
        inProgress = inProgress.stream().map(b -> b.withPayee(names.get(b.paymentId()))).toList();
        LocalDate earliest = page.earliestAvailableDate();
        // A payment that has an entry on this page is told by its entry.
        Set<String> booked = new HashSet<>();
        joined.values().forEach(b -> booked.add(b.paymentId()));
        List<NotSent> notSent = between.payments().stream().filter(x -> !booked.contains(x.payment().paymentId()))
                .map(x -> new NotSent(x.at(), x.payment().withPayee(names.get(x.payment().paymentId())))).toList();
        return new Page(items, inProgress, notSent, between.next(), between.next() != null,
                earliest != null && earliest.isAfter(from) ? earliest : null);
    }

    /** Payments that were not sent and stand between the entries of one page, and the cursor of the next page or null. */
    private record Between(List<NotSent> payments, String next) {
    }

    /**
     * Reads from where the page before ended down to the oldest entry of this page, and on the last page down to the start of the activity,
     * so each payment is on one page. When there are more than a page holds, the next page starts with the rest.
     */
    private Between between(String tenantId, String partyId, String accountId, ActivityCursor at, CoreEntries.Page page, Instant start, int n) {
        String core = page.hasNext() ? page.nextCursor() : null;
        if (at.before() == null) {
            return new Between(List.of(), core); // a cursor given before this list existed goes on without it
        }
        Instant down = page.hasNext() ? page.data().stream().map(this::instantOf).filter(Objects::nonNull).min(Instant::compareTo)
                .map(i -> i.truncatedTo(ChronoUnit.MICROS)).orElse(null) : start;
        if (down == null || !down.isBefore(at.before().at())) {
            return new Between(List.of(), core == null ? null : new ActivityCursor(at.before(), core).text());
        }
        List<NotSent> found = references.notSent(tenantId, partyId, accountId, at.before(), down, props.notConfirmedReasons(), n + 1);
        if (found.size() > n) {
            NotSent last = found.get(n - 1);
            return new Between(found.subList(0, n), new ActivityCursor(new Position(last.at(), last.payment().paymentId()), core).text());
        }
        return new Between(found, core == null ? null : new ActivityCursor(new Position(down, ""), core).text());
    }

    /** When an entry stands in the activity, as the app shows it: when it posted, else the start of its booking day. */
    private Instant instantOf(Entry e) {
        return e.postedAt() != null ? e.postedAt() : e.bookingDate() == null ? null : e.bookingDate().atStartOfDay(zone).toInstant();
    }

    @Override
    public Optional<Detail> entry(String tenantId, String partyId, String accountId, String reference) {
        CoreEntries.Page page = core.list(tenantId, partyId, accountId, null, reference, null, 1)
                .orElseThrow(() -> ProblemException.notFound("ACCOUNT_NOT_FOUND", "Account " + accountId + " not found."));
        if (page.data().isEmpty()) {
            return Optional.empty();
        }
        Entry e = page.data().get(0);
        Brief b = references.byReference(tenantId, partyId, List.of(reference)).get(reference);
        return Optional.of(new Detail(item(e, b == null ? null : b.withPayee(payees.asConfirmed(tenantId, b.paymentId()))), e.payerNote()));
    }

    @Override
    public Receipt receipt(String tenantId, String partyId, String paymentId, String deviceId) {
        PaymentOrderV2 o = orders.find(tenantId, paymentId).filter(x -> x.partyId().equals(partyId))
                .orElseThrow(() -> ProblemException.notFound("PAYMENT_NOT_FOUND", "Payment order " + paymentId + " not found."));
        String hubRef = o.submission() == null ? null : o.submission().hubReference();
        Brief b = new Brief(o.paymentId(), o.paymentType(), o.status().name(), payees.asConfirmed(tenantId, paymentId),
                o.creditorReference() != null ? o.creditorReference() : o.remittance(), hubRef, o.endToEndId(), o.debtorAccountId(),
                o.amount(), o.createdAt(), o.settledAt(), o.uetr(), o.hubPending(),
                "ACCOUNT".equals(o.creditorKind()) ? o.creditorField("accountNumber") : null);
        String entryId = null;
        LocalDate booked = null;
        if (hubRef != null) {
            try {
                Optional<CoreEntries.Page> p = core.list(tenantId, partyId, o.debtorAccountId(), null, hubRef, null, 1);
                if (p.isPresent() && !p.get().data().isEmpty()) {
                    entryId = p.get().data().get(0).entryId();
                    booked = p.get().data().get(0).bookingDate();
                }
            } catch (RuntimeException e) {
                // The receipt is ours; the core's entry is a detail. A core that cannot answer leaves it out.
            }
        }
        return new Receipt(b, entryId, booked, recalls.latestForPayment(tenantId, paymentId).orElse(null),
                recallUseCase.assess(tenantId, partyId, paymentId, deviceId));
    }

    /** An entry of the customer's own payment names the payee as the payment does: the core masks names its own way, and one payee reads one way. */
    private static Item item(Entry e, Brief b) {
        String counterparty = b != null && b.payeeName() != null ? b.payeeName() : e.counterpartyNameMasked();
        boolean named = counterparty != null && !counterparty.isBlank();
        return new Item(e.entryId(), e.direction(), e.amount(), e.entryType(), e.bookingDate(), e.postedAt(), e.reference(),
                named ? counterparty : null, named ? null : e.description(), b);
    }
}
