package com.horus.bap.payments.adapter.in.web;

import com.horus.bap.commons.money.Money;
import com.horus.bap.commons.web.Caller;
import com.horus.bap.commons.web.ProblemException;
import com.horus.bap.payments.application.port.in.AlertUseCase;
import com.horus.bap.payments.config.M4Properties;
import com.horus.bap.payments.domain.model.PaymentAlert;
import java.time.Instant;
import java.util.List;
import org.springframework.security.access.prepost.PreAuthorize;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;

/** The customer's alert list (#320, #321). Called by {@code payments-bff} for the customer in {@code X-Customer-Id}. */
@RestController
@RequestMapping("/api/v1/payment-alerts")
class AlertController {

    private final AlertUseCase alerts;
    private final M4Properties.Alerts props;

    AlertController(AlertUseCase alerts, M4Properties.Alerts props) {
        this.alerts = alerts;
        this.props = props;
    }

    record MoneyDto(String currency, long amountMinor) {
        static MoneyDto of(Money m) {
            return m == null ? null : new MoneyDto(m.currency().getCurrencyCode(), m.minorUnits());
        }
    }

    record AlertDto(String alertId, String kind, String topic, String title, String body, String paymentId, String accountId, MoneyDto amount,
                    String counterpartyNameMasked, String reasonCode, String entryReference, Instant createdAt) {
        static AlertDto of(PaymentAlert a) {
            return new AlertDto(a.alertId(), a.kind().contractKind(), a.kind().topic(), a.title(), a.body(), a.paymentId(), a.accountId(),
                    MoneyDto.of(a.amount()), a.counterparty(), a.reasonCode(), a.entryReference(), a.createdAt());
        }
    }

    record AlertPage(List<AlertDto> data, String nextCursor, boolean hasNext) {
    }

    @GetMapping
    @PreAuthorize("hasAnyAuthority('SCOPE_svc:payments.read', 'SCOPE_svc:payments.customer.read')")
    AlertPage list(@RequestParam(required = false) String cursor, @RequestParam(required = false) Integer limit) {
        int n = limit == null ? props.pageSize() : limit;
        if (n < 1 || n > 100) {
            throw ProblemException.validation("limit", "limit must be 1 to 100");
        }
        Caller caller = Caller.current();
        AlertUseCase.Page p = alerts.list(caller.tenantId(), caller.requireCustomer(), validCursor(cursor), n);
        return new AlertPage(p.data().stream().map(AlertDto::of).toList(), p.nextCursor(), p.nextCursor() != null);
    }

    private static String validCursor(String cursor) {
        if (cursor == null || cursor.isBlank()) {
            return null;
        }
        int bar = cursor.indexOf('|');
        try {
            if (bar > 0 && bar < cursor.length() - 1) {
                Instant.parse(cursor.substring(0, bar));
                return cursor;
            }
        } catch (RuntimeException e) {
            // falls through
        }
        throw ProblemException.validation("cursor", "is not a cursor of this list");
    }
}
