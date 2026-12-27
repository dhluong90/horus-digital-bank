package com.horus.bap.payments.adapter.in.web;

import com.horus.bap.commons.web.Caller;
import com.horus.bap.commons.web.ProblemException;
import com.horus.bap.payments.adapter.in.web.OrderV2Dtos.MoneyV2;
import com.horus.bap.payments.application.port.in.OrderV2UseCase;
import com.horus.bap.payments.application.service.MaskedPayees;
import com.horus.bap.payments.domain.model.v2.PaymentOrderV2;
import java.time.Instant;
import java.time.LocalDate;
import java.util.List;
import java.util.Map;
import org.springframework.http.CacheControl;
import org.springframework.http.ResponseEntity;
import org.springframework.security.access.prepost.PreAuthorize;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;

/**
 * The customer's one-off scheduled payments (#311). Called by the channel BFF with a service token; {@code partyId} is the customer it
 * acts for and the query is by that party only, so another customer's payment is never in the answer. The payee is named as the customer confirmed it.
 */
@RestController
@RequestMapping("/api/v1/scheduled-payments")
class ScheduledPaymentController {

    private static final String READ = CustomerAccess.READ;

    private final OrderV2UseCase orders;
    private final MaskedPayees payees;

    ScheduledPaymentController(OrderV2UseCase orders, MaskedPayees payees) {
        this.orders = orders;
        this.payees = payees;
    }

    /** @param runsOn the working day the payment runs on, after the calendar moved a weekend or holiday to the next working day (D-111) */
    record ScheduledPaymentDto(String paymentId, String paymentType, String status, String fromAccountId, MoneyV2 amount, String payeeName,
                               String reference, LocalDate runsOn, Instant createdAt) {
        static ScheduledPaymentDto of(PaymentOrderV2 o, String payee) {
            return new ScheduledPaymentDto(o.paymentId(), o.paymentType(), o.status().name(), o.debtorAccountId(), MoneyV2.of(o.amount()),
                    payee, o.creditorReference() != null ? o.creditorReference() : o.remittance(), o.requestedExecutionDate(), o.createdAt());
        }
    }

    record ScheduledPaymentPage(List<ScheduledPaymentDto> data, String nextCursor, boolean hasNext) {
    }

    @GetMapping
    @PreAuthorize(READ)
    ResponseEntity<ScheduledPaymentPage> list(@RequestParam String partyId, @RequestParam(required = false) String cursor,
                                              @RequestParam(defaultValue = "20") int limit) {
        if (limit < 1 || limit > 100) {
            throw ProblemException.validation("limit", "must be between 1 and 100");
        }
        if (partyId.isBlank()) {
            throw ProblemException.validation("partyId", "is required");
        }
        CustomerAccess.requireOwnParty(partyId);
        OrderV2UseCase.Page page;
        try {
            page = orders.scheduledOneOffs(Caller.current().tenantId(), partyId, cursor, limit);
        } catch (IllegalArgumentException | java.time.format.DateTimeParseException e) {
            throw ProblemException.validation("cursor", "is not a cursor of this list");
        }
        Map<String, String> names = payees.asConfirmed(Caller.current().tenantId(), page.data().stream().map(v -> v.order().paymentId()).toList());
        return ResponseEntity.ok().cacheControl(CacheControl.noStore()).body(new ScheduledPaymentPage(
                page.data().stream().map(v -> ScheduledPaymentDto.of(v.order(), names.get(v.order().paymentId()))).toList(), page.nextCursor(),
                page.nextCursor() != null));
    }
}
