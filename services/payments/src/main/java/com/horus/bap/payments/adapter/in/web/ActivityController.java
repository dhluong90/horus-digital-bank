package com.horus.bap.payments.adapter.in.web;

import com.horus.bap.commons.money.Money;
import com.horus.bap.commons.web.Caller;
import com.horus.bap.commons.web.ProblemException;
import com.horus.bap.payments.application.port.in.ActivityUseCase;
import com.horus.bap.payments.application.port.out.CoreAccounts.CoreUnavailable;
import com.horus.bap.payments.application.port.out.OrderReferences.Brief;
import java.time.Instant;
import java.time.LocalDate;
import java.util.List;
import java.util.Set;
import org.springframework.http.CacheControl;
import org.springframework.http.ResponseEntity;
import org.springframework.security.access.prepost.PreAuthorize;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.RequestHeader;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;

/**
 * Activity and receipts read from the core (#322, DB-Q-08). The response holds names and notes of other people, so it is never
 * cached. A core that cannot answer is {@code 503 CORE_UNAVAILABLE}, never an empty or an old list.
 */
@RestController
class ActivityController {

    private static final String READ = "hasAnyAuthority('SCOPE_svc:payments.read', 'SCOPE_svc:payments.customer.read')";

    private final ActivityUseCase activity;

    ActivityController(ActivityUseCase activity) {
        this.activity = activity;
    }

    record MoneyDto(String currency, long amountMinor) {
        static MoneyDto of(Money m) {
            return m == null ? null : new MoneyDto(m.currency().getCurrencyCode(), m.minorUnits());
        }
    }

    record PaymentDto(String paymentId, String paymentType, String status, String payeeName, String reference, String endToEndId,
                      MoneyDto amount, Instant createdAt, Instant settledAt, boolean pending, String fromAccountId,
                      String toAccountId) {
        /** The payment types that move money between two accounts of the customer; only these name the receiving account. */
        private static final Set<String> OWN = Set.of("OWN_TRANSFER", "INTERNAL_TRANSFER", "SG_INTERNAL_OWN");

        static PaymentDto of(Brief b) {
            if (b == null) {
                return null;
            }
            boolean own = OWN.contains(b.paymentType());
            return new PaymentDto(b.paymentId(), b.paymentType(), b.status(), b.payeeName(), b.reference(), b.endToEndId(),
                    MoneyDto.of(b.amount()), b.createdAt(), b.settledAt(), b.hubPending(), own ? b.debtorAccountId() : null,
                    own ? b.creditorAccountId() : null);
        }
    }

    record ItemDto(String entryId, String direction, MoneyDto amount, String entryType, LocalDate bookingDate, Instant postedAt,
                   String reference, String counterpartyNameMasked, String description, PaymentDto payment) {
        static ItemDto of(ActivityUseCase.Item i) {
            return new ItemDto(i.entryId(), i.direction(), MoneyDto.of(i.amount()), i.entryType(), i.bookingDate(), i.postedAt(),
                    i.reference(), i.counterpartyNameMasked(), i.description(), PaymentDto.of(i.payment()));
        }
    }

    record NotSentDto(Instant at, PaymentDto payment) {
    }

    record ActivityPage(List<ItemDto> data, List<PaymentDto> inProgress, List<NotSentDto> notSent, String nextCursor, boolean hasNext,
                        LocalDate earliestAvailableDate) {
    }

    record EntryDetail(ItemDto entry, String payerNote) {
    }

    record RecallSummary(String recallId, String status, String caseReference, Instant requestedAt, Instant answeredAt) {
    }

    /** Whether the customer may ask for this payment back now; the server decides, the app only shows it (D-113, D-139). */
    record RecallOptions(boolean allowed, String reasonCode, String message, boolean stepUpRequired) {
    }

    record ReceiptDto(PaymentDto payment, String fromAccountId, String hubReference, String uetr, String coreEntryId,
                      LocalDate bookingDate, RecallSummary recall, RecallOptions recallOptions) {
    }

    @GetMapping("/api/v1/accounts/{accountId}/activity")
    @PreAuthorize(READ)
    ResponseEntity<ActivityPage> list(@PathVariable String accountId, @RequestParam(required = false) String cursor,
                                      @RequestParam(required = false) Integer limit) {
        if (limit != null && (limit < 1 || limit > 100)) {
            throw ProblemException.validation("limit", "limit must be 1 to 100");
        }
        Caller caller = Caller.current();
        ActivityUseCase.Page p = read(() -> activity.activity(caller.tenantId(), caller.requireCustomer(), accountId, cursor, limit));
        return noStore(new ActivityPage(p.data().stream().map(ItemDto::of).toList(),
                p.inProgress().stream().map(PaymentDto::of).toList(),
                p.notSent().stream().map(x -> new NotSentDto(x.at(), PaymentDto.of(x.payment()))).toList(), p.nextCursor(), p.hasNext(), p.earliestAvailableDate()));
    }

    @GetMapping("/api/v1/accounts/{accountId}/activity/entry")
    @PreAuthorize(READ)
    ResponseEntity<EntryDetail> entry(@PathVariable String accountId, @RequestParam String reference) {
        Caller caller = Caller.current();
        ActivityUseCase.Detail d = read(() -> activity.entry(caller.tenantId(), caller.requireCustomer(), accountId, reference))
                .orElseThrow(() -> ProblemException.notFound("ENTRY_NOT_FOUND", "No entry with this reference."));
        return noStore(new EntryDetail(ItemDto.of(d.item()), d.payerNote()));
    }

    @GetMapping("/api/v1/payment-orders/{paymentId}/receipt")
    @PreAuthorize(READ)
    ResponseEntity<ReceiptDto> receipt(@PathVariable String paymentId,
                                       @RequestHeader(value = "X-Device-Id", required = false) String deviceId) {
        Caller caller = Caller.current();
        ActivityUseCase.Receipt r = read(() -> activity.receipt(caller.tenantId(), caller.requireCustomer(), paymentId, deviceId));
        Brief b = r.payment();
        RecallSummary recall = r.recall() == null ? null : new RecallSummary(r.recall().recallId(), r.recall().status().name(),
                r.recall().caseReference(), r.recall().requestedAt(), r.recall().answeredAt());
        return noStore(new ReceiptDto(PaymentDto.of(b), b.debtorAccountId(), b.hubReference(), b.uetr(), r.coreEntryId(), r.bookingDate(),
                recall, new RecallOptions(r.recallOptions().allowed(), r.recallOptions().reasonCode(), r.recallOptions().message(),
                        r.recallOptions().stepUpRequired())));
    }

    private static <T> T read(java.util.function.Supplier<T> call) {
        try {
            return call.get();
        } catch (CoreUnavailable e) {
            throw ProblemException.unavailable("CORE_UNAVAILABLE", "The account records cannot be read right now. Try again shortly.");
        } catch (IllegalArgumentException e) {
            throw ProblemException.validation("cursor", "is not a cursor of this account");
        }
    }

    private static <T> ResponseEntity<T> noStore(T body) {
        return ResponseEntity.ok().cacheControl(CacheControl.noStore()).body(body);
    }
}
