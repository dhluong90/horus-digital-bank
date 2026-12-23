package com.horus.bap.paymentsbff.adapter.in.web;

import com.horus.bap.commons.web.Caller;
import com.horus.bap.commons.web.ProblemException;
import com.horus.bap.paymentsbff.application.port.out.OverseasGateway;
import java.util.LinkedHashMap;
import java.util.Map;
import java.util.regex.Pattern;
import org.springframework.http.ResponseEntity;
import org.springframework.security.access.prepost.PreAuthorize;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RestController;
import tools.jackson.databind.JsonNode;

/**
 * Overseas payments for the app (M6, #333 to #336): the firm quote before the customer confirms, the corridors on offer and the tracking of
 * a payment sent. The tenant and the customer are the session's; no body names one. Payments decides what a quote, a cap or a step is.
 */
@RestController
class OverseasController {

    private static final Pattern PAYMENT_ID = Pattern.compile("^pmt_[0-9A-Za-z_-]{20,64}$");

    private final OverseasGateway overseas;

    OverseasController(OverseasGateway overseas) {
        this.overseas = overseas;
    }

    record QuoteBody(String paymentType, Map<String, Object> debtorAccount, String country, Map<String, Object> creditAmount) {
    }

    @PostMapping("/v1/payments/fx-quotes")
    @PreAuthorize("hasAuthority('SCOPE_payments:write')")
    ResponseEntity<JsonNode> quote(@RequestBody QuoteBody b) {
        if (b == null || b.paymentType() == null || b.paymentType().isBlank() || b.country() == null || b.debtorAccount() == null
                || b.creditAmount() == null) {
            throw ProblemException.validation("body", "send paymentType, debtorAccount, country and creditAmount");
        }
        Map<String, Object> body = new LinkedHashMap<>();
        body.put("paymentType", b.paymentType());
        body.put("debtorAccount", b.debtorAccount());
        body.put("country", b.country());
        body.put("creditAmount", b.creditAmount());
        Caller caller = Caller.current();
        return ResponseEntity.ok().header("Cache-Control", "no-store").body(overseas.quote(caller.tenantId(), caller.requireCustomer(), body));
    }

    @GetMapping("/v1/payments/overseas/corridors")
    @PreAuthorize("hasAuthority('SCOPE_payments:read')")
    ResponseEntity<JsonNode> corridors() {
        Caller caller = Caller.current();
        return ResponseEntity.ok().header("Cache-Control", "no-store").body(overseas.corridors(caller.tenantId(), caller.requireCustomer()));
    }

    @GetMapping("/v1/payments/{paymentId}/tracking")
    @PreAuthorize("hasAuthority('SCOPE_payments:read')")
    ResponseEntity<JsonNode> tracking(@PathVariable String paymentId) {
        if (!PAYMENT_ID.matcher(paymentId).matches()) {
            throw ProblemException.notFound("PAYMENT_NOT_FOUND", "Payment " + paymentId + " not found.");
        }
        Caller caller = Caller.current();
        return ResponseEntity.ok().header("Cache-Control", "no-store").body(overseas.tracking(caller.tenantId(), caller.requireCustomer(), paymentId));
    }
}
