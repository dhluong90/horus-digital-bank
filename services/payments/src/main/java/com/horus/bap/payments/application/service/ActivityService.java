package com.horus.bap.payments.application.service;

import com.horus.bap.commons.web.ProblemException;
import com.horus.bap.payments.application.port.in.ActivityUseCase;
import com.horus.bap.payments.application.port.in.RecallUseCase;
import com.horus.bap.payments.application.port.out.CoreEntries;
import com.horus.bap.payments.application.port.out.CoreEntries.Entry;
import com.horus.bap.payments.application.port.out.OrderReferences;
import com.horus.bap.payments.application.port.out.OrderReferences.Brief;
import com.horus.bap.payments.application.port.out.OrderV2Store;
import com.horus.bap.payments.application.port.out.RecallStore;
import com.horus.bap.payments.config.M4Properties;
import com.horus.bap.payments.domain.model.HolderNameMask;
import com.horus.bap.payments.domain.model.v2.PaymentOrderV2;
import java.time.Clock;
import java.time.LocalDate;
import java.time.ZoneId;
import java.util.ArrayList;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Set;

/**
 * Activity and receipts (#322). Entries are read from the core for every call and never kept (DB-Q-08); our orders are joined in
 * where the core's reference is the order's hub reference, or the reference of its return. One account at a time (D-118), 20 a page
 * and 12 months back by default (D-116). The payer's note is returned only by {@link #entry}, for the owner's detail screen (D-115).
 */
public class ActivityService implements ActivityUseCase {

    private final CoreEntries core;
    private final OrderReferences references;
    private final OrderV2Store orders;
    private final RecallStore recalls;
    private final RecallUseCase recallUseCase;
    private final Clock clock;
    private final ZoneId zone;
    private final M4Properties.Activity props;

    public ActivityService(CoreEntries core, OrderReferences references, OrderV2Store orders, RecallStore recalls, RecallUseCase recallUseCase,
                           Clock clock, ZoneId zone, M4Properties.Activity props) {
        this.recallUseCase = recallUseCase;
        this.core = core;
        this.references = references;
        this.orders = orders;
        this.recalls = recalls;
        this.clock = clock;
        this.zone = zone;
        this.props = props;
    }

    @Override
    public Page activity(String tenantId, String partyId, String accountId, String cursor, Integer limit) {
        int n = limit == null ? props.pageSize() : Math.max(1, Math.min(limit, props.maxPageSize()));
        LocalDate from = LocalDate.now(clock.withZone(zone)).minusMonths(props.lookbackMonths());
        CoreEntries.Page page = core.list(tenantId, partyId, accountId, from, null, cursor, n)
                .orElseThrow(() -> ProblemException.notFound("ACCOUNT_NOT_FOUND", "Account " + accountId + " not found."));
        Set<String> refs = new LinkedHashSet<>();
        page.data().forEach(e -> {
            if (e.reference() != null) {
                refs.add(e.reference());
            }
        });
        Map<String, Brief> joined = references.byReference(tenantId, partyId, refs);
        List<Item> items = new ArrayList<>();
        for (Entry e : page.data()) {
            items.add(item(e, e.reference() == null ? null : joined.get(e.reference())));
        }
        List<Brief> inProgress = cursor == null && props.inProgress() > 0
                ? references.inProgress(tenantId, partyId, accountId, props.inProgress()).stream().map(ActivityService::masked).toList()
                : List.of();
        LocalDate earliest = page.earliestAvailableDate();
        return new Page(items, inProgress, page.nextCursor(), page.hasNext(), earliest != null && earliest.isAfter(from) ? earliest : null);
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
        return Optional.of(new Detail(item(e, b), e.payerNote()));
    }

    @Override
    public Receipt receipt(String tenantId, String partyId, String paymentId, String deviceId) {
        PaymentOrderV2 o = orders.find(tenantId, paymentId).filter(x -> x.partyId().equals(partyId))
                .orElseThrow(() -> ProblemException.notFound("PAYMENT_NOT_FOUND", "Payment order " + paymentId + " not found."));
        String hubRef = o.submission() == null ? null : o.submission().hubReference();
        Brief b = masked(new Brief(o.paymentId(), o.paymentType(), o.status().name(), o.creditorDisplayName(),
                o.creditorReference() != null ? o.creditorReference() : o.remittance(), hubRef, o.endToEndId(), o.debtorAccountId(),
                o.amount(), o.createdAt(), o.settledAt(), o.uetr(), o.hubPending(),
                "ACCOUNT".equals(o.creditorKind()) ? o.creditorField("accountNumber") : null));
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

    private static Item item(Entry e, Brief b) {
        boolean named = e.counterpartyNameMasked() != null && !e.counterpartyNameMasked().isBlank();
        return new Item(e.entryId(), e.direction(), e.amount(), e.entryType(), e.bookingDate(), e.postedAt(), e.reference(),
                named ? e.counterpartyNameMasked() : null, named ? null : e.description(), b == null ? null : masked(b));
    }

    /**
     * The payee name leaves with the core's mask, a letter of each word and {@code ***}, so it reads the same here as on the entry the core
     * holds. That is never more than the order's own mask (D-099) shows. Masking twice changes nothing.
     */
    private static Brief masked(Brief b) {
        return new Brief(b.paymentId(), b.paymentType(), b.status(), b.payeeName() == null ? null : HolderNameMask.maskInitials(b.payeeName()),
                b.reference(), b.hubReference(), b.endToEndId(), b.debtorAccountId(), b.amount(), b.createdAt(), b.settledAt(), b.uetr(), b.hubPending(),
                b.creditorAccountId());
    }
}
