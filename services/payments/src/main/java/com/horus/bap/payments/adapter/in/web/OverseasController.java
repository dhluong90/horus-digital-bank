package com.horus.bap.payments.adapter.in.web;

import com.horus.bap.commons.money.Money;
import com.horus.bap.commons.web.Caller;
import com.horus.bap.commons.web.ProblemException;
import com.horus.bap.payments.adapter.in.web.OrderV2Dtos.MoneyV2;
import com.horus.bap.payments.application.port.in.FxQuoteUseCase;
import com.horus.bap.payments.application.port.in.OverseasTrackingUseCase;
import com.horus.bap.payments.application.service.OverseasPolicy;
import com.horus.bap.payments.domain.model.v2.FxQuote;
import java.time.Instant;
import java.util.List;
import java.util.Map;
import org.springframework.security.access.prepost.PreAuthorize;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;

/**
 * Overseas payments (M6, #333 to #336): the firm FX quote, the corridors a customer may pay, and the tracking of a payment sent.
 * Asking for a quote only reads (it is a query, so it takes no idempotency key), but it costs the hub a quote, so the number a customer
 * holds is capped. The tenant is the caller's.
 */
@RestController
class OverseasController {

    private static final String WRITE = "hasAnyAuthority('SCOPE_payments:write', 'SCOPE_svc:payments.write', "
            + "'SCOPE_svc:payments.customer.write')";
    private static final String READ = "hasAnyAuthority('SCOPE_payments:read', 'SCOPE_svc:payments.read', "
            + "'SCOPE_svc:payments.customer.read', 'SCOPE_payments:write', 'SCOPE_svc:payments.write', 'SCOPE_svc:payments.customer.write')";

    private final FxQuoteUseCase quotes;
    private final OverseasTrackingUseCase tracking;

    OverseasController(FxQuoteUseCase quotes, OverseasTrackingUseCase tracking) {
        this.quotes = quotes;
        this.tracking = tracking;
    }

    /** The customer is the token's; a {@code partyId} in the body is not read. */
    record QuoteRequestDto(String partyId, String paymentType, Map<String, Object> debtorAccount, String country, MoneyV2 creditAmount) {
    }

    record DisplayRateDto(String baseCurrency, String quoteCurrency, String value) {
    }

    record FeeOptionDto(String chargeBearer, MoneyV2 fee, MoneyV2 total, boolean estimate) {
    }

    record FxQuoteDto(String quoteId, String paymentType, String country, MoneyV2 creditAmount, MoneyV2 convertedAmount, String rate,
                      DisplayRateDto displayRate, List<FeeOptionDto> feeOptions, Instant quotedAt, Instant expiresAt) {
    }

    @PostMapping("/api/v2/fx-quotes")
    @PreAuthorize(WRITE)
    FxQuoteDto quote(@RequestBody QuoteRequestDto b) {
        if (b == null || blank(b.paymentType())) {
            throw ProblemException.validation("paymentType", "is required");
        }
        if (b.debtorAccount() == null || !(b.debtorAccount().get("accountId") instanceof String acc) || acc.isBlank()) {
            throw ProblemException.validation("debtorAccount.accountId", "is required");
        }
        if (blank(b.country())) {
            throw ProblemException.validation("country", "is required");
        }
        if (b.creditAmount() == null || b.creditAmount().currency() == null || b.creditAmount().amountMinor() == null
                || b.creditAmount().amountMinor() <= 0) {
            throw ProblemException.validation("creditAmount", "needs a currency and a positive amountMinor");
        }
        Money credit;
        try {
            credit = Money.ofMinor(b.creditAmount().currency(), b.creditAmount().amountMinor());
        } catch (RuntimeException e) {
            throw ProblemException.validation("creditAmount.currency", "is not a currency");
        }
        Caller caller = Caller.current();
        FxQuote q = quotes.quote(new FxQuoteUseCase.Ask(caller.tenantId(), caller.requireCustomer(), b.paymentType(), acc, b.country(), credit));
        return new FxQuoteDto(q.quoteId(), b.paymentType(), q.country(), MoneyV2.of(q.creditAmount()), MoneyV2.of(q.convertedAmount()),
                q.rate(), q.displayRate() == null ? null
                        : new DisplayRateDto(q.displayRate().baseCurrency(), q.displayRate().quoteCurrency(), q.displayRate().value()),
                q.options().stream().map(o -> new FeeOptionDto(o.chargeBearer(), MoneyV2.of(o.fee()), MoneyV2.of(o.total()), o.estimate()))
                        .toList(),
                q.quotedAt(), q.expiresAt());
    }

    record PurposeDto(String code, String label) {
    }

    record RouteDto(String route, MoneyV2 cap, boolean purposeRequired, List<PurposeDto> purposes, List<String> beneficiaryFields,
                    List<String> identifierMethods) {
    }

    record CorridorDto(String country, String name, String currency, List<RouteDto> routes) {
    }

    record CorridorsDto(List<CorridorDto> data) {
    }

    @GetMapping("/api/v2/overseas/corridors")
    @PreAuthorize(READ)
    CorridorsDto corridors() {
        List<CorridorDto> data = quotes.corridors().stream().map(c -> new CorridorDto(c.country(), c.name(), c.currency(),
                c.routes().entrySet().stream().map(e -> route(e.getKey(), e.getValue())).sorted(java.util.Comparator.comparing(RouteDto::route))
                        .toList())).toList();
        return new CorridorsDto(data);
    }

    private static RouteDto route(String name, OverseasPolicy.Route r) {
        return new RouteDto(name, MoneyV2.of(r.cap()), r.purposeRequired(),
                r.purposes().entrySet().stream().map(e -> new PurposeDto(e.getKey(), e.getValue())).toList(),
                r.beneficiaryFields().stream().map(Enum::name).toList(), List.copyOf(r.identifierMethods()));
    }

    record TrackingEntryDto(String step, int sequence, String title, String line, String agentName, Instant trackedAt) {
    }

    record WordingDto(String title, String line) {
    }

    record TrackingDto(String paymentId, String status, List<TrackingEntryDto> steps, boolean late, WordingDto lateNotice) {
    }

    @GetMapping("/api/v2/payment-orders/{paymentId}/tracking")
    @PreAuthorize(READ)
    TrackingDto track(@PathVariable String paymentId, @RequestParam(required = false) String partyId) {
        Caller caller = Caller.current(); // the customer is the token's; a partyId in the query is not read
        var t = tracking.read(caller.tenantId(), caller.requireCustomer(), paymentId);
        return new TrackingDto(t.paymentId(), t.status(),
                t.steps().stream().map(e -> new TrackingEntryDto(e.step(), e.sequence(), e.title(), e.line(), e.agentName(), e.trackedAt()))
                        .toList(),
                t.late(), t.lateNotice() == null ? null : new WordingDto(t.lateNotice().title(), t.lateNotice().line()));
    }

    private static boolean blank(String s) {
        return s == null || s.isBlank();
    }
}
