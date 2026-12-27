package com.horus.bap.paymentsbff.adapter.in.web;

import com.horus.bap.commons.web.Caller;
import com.horus.bap.commons.web.ProblemException;
import com.horus.bap.paymentsbff.application.port.out.ActivityGateway;
import com.horus.bap.paymentsbff.config.DeviceProperties;
import com.horus.bap.paymentsbff.config.MethodsProperties;
import com.horus.bap.paymentsbff.config.WordingProperties;
import java.util.regex.Pattern;
import org.springframework.http.HttpHeaders;
import org.springframework.http.MediaType;
import org.springframework.http.ResponseEntity;
import org.springframework.security.access.prepost.PreAuthorize;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestHeader;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.node.ObjectNode;

/**
 * Alerts, getting a payment back, activity and receipts (#318 to #322). The tenant and customer are the session's; no path or body
 * names one. Payments answers; this service adds the wording of where a payment stands. Nothing here is cached: the answers hold
 * other people's names and notes.
 */
@RestController
@RequestMapping("/v1/payments")
class ActivityController {

    private static final Pattern ID = Pattern.compile("^[0-9A-Za-z_.-]{1,64}$");
    private static final Pattern REASON = Pattern.compile("^[A-Z_]{1,32}$");
    private static final Pattern PAYMENT_ID = Pattern.compile("^pmt_[0-9A-Z]{26}$");
    private static final int MAX_EVIDENCE = 500;

    private final ActivityGateway payments;
    private final WordingProperties wording;
    private final DeviceProperties device;
    private final MethodsProperties methods;

    ActivityController(ActivityGateway payments, WordingProperties wording, DeviceProperties device, MethodsProperties methods) {
        this.payments = payments;
        this.wording = wording;
        this.device = device;
        this.methods = methods;
    }

    /** @param stepUpToken one-time token, sent only when the answer to the receipt said {@code recallOptions.stepUpRequired} */
    record RecallRequest(String reason, String evidence, String stepUpToken) {
    }

    /** The device the customer signed in on, from the verified token; null when the token carries none. */
    private String deviceOfSession() {
        if (org.springframework.security.core.context.SecurityContextHolder.getContext().getAuthentication()
                instanceof org.springframework.security.oauth2.server.resource.authentication.JwtAuthenticationToken jwt) {
            String id = jwt.getToken().getClaimAsString(device.claim());
            return id == null || id.isBlank() || id.length() > 128 ? null : id;
        }
        return null;
    }

    @GetMapping("/recall-reasons")
    @PreAuthorize("hasAuthority('SCOPE_payments:read')")
    ResponseEntity<JsonNode> recallReasons() {
        Caller c = Caller.current();
        return noStore(payments.recallReasons(c.tenantId(), c.requireCustomer()));
    }

    @GetMapping("/alerts")
    @PreAuthorize("hasAuthority('SCOPE_payments:read')")
    ResponseEntity<JsonNode> alerts(@RequestParam(required = false) String cursor, @RequestParam(required = false) Integer limit) {
        if (limit != null && (limit < 1 || limit > 100) || cursor != null && cursor.length() > 256) {
            throw ProblemException.validation("limit", "limit is 1 to 100; cursor is at most 256 characters");
        }
        Caller c = Caller.current();
        return noStore(payments.alerts(c.tenantId(), c.requireCustomer(), cursor, limit));
    }

    @PostMapping("/{paymentId}/recall")
    @PreAuthorize("hasAuthority('SCOPE_payments:write')")
    ResponseEntity<JsonNode> recall(@RequestHeader("Idempotency-Key") String key, @PathVariable String paymentId,
                                    @RequestBody RecallRequest b) {
        paymentId(paymentId);
        if (b == null || b.reason() == null || !REASON.matcher(b.reason()).matches()) {
            throw ProblemException.validation("reason", "is required, an upper case code");
        }
        if (b.evidence() != null && b.evidence().length() > MAX_EVIDENCE) {
            throw ProblemException.validation("evidence", "is at most " + MAX_EVIDENCE + " characters");
        }
        if (b.stepUpToken() != null && b.stepUpToken().length() > 100) {
            throw ProblemException.validation("stepUpToken", "is at most 100 characters");
        }
        Caller c = Caller.current();
        return ResponseEntity.status(201).header(HttpHeaders.CACHE_CONTROL, "no-store")
                .body(payments.requestRecall(c.tenantId(), c.requireCustomer(), key, paymentId, b.reason(), b.evidence(), b.stepUpToken(),
                        deviceOfSession()));
    }

    @GetMapping("/{paymentId}/recall")
    @PreAuthorize("hasAuthority('SCOPE_payments:read')")
    ResponseEntity<JsonNode> recallOf(@PathVariable String paymentId) {
        paymentId(paymentId);
        Caller c = Caller.current();
        return noStore(payments.recallOf(c.tenantId(), c.requireCustomer(), paymentId));
    }

    @GetMapping("/accounts/{accountId}/activity")
    @PreAuthorize("hasAuthority('SCOPE_payments:read')")
    ResponseEntity<JsonNode> activity(@PathVariable String accountId, @RequestParam(required = false) String cursor,
                                      @RequestParam(required = false) Integer limit) {
        id("accountId", accountId);
        if (limit != null && (limit < 1 || limit > 100) || cursor != null && cursor.length() > 512) {
            throw ProblemException.validation("limit", "limit is 1 to 100; cursor is at most 512 characters");
        }
        Caller c = Caller.current();
        JsonNode page = payments.activity(c.tenantId(), c.requireCustomer(), accountId, cursor, limit);
        for (JsonNode item : page.path("data")) {
            addWords(item.path("payment"));
        }
        for (JsonNode inProgress : page.path("inProgress")) {
            addWords(inProgress);
        }
        return noStore(page);
    }

    @GetMapping("/accounts/{accountId}/activity/entry")
    @PreAuthorize("hasAuthority('SCOPE_payments:read')")
    ResponseEntity<JsonNode> entry(@PathVariable String accountId, @RequestParam String reference) {
        id("accountId", accountId);
        if (reference.isBlank() || reference.length() > 64) {
            throw ProblemException.validation("reference", "is 1 to 64 characters");
        }
        Caller c = Caller.current();
        JsonNode entry = payments.entry(c.tenantId(), c.requireCustomer(), accountId, reference);
        addWords(entry.path("entry").path("payment"));
        return noStore(entry);
    }

    @GetMapping(value = "/{paymentId}/receipt", produces = MediaType.APPLICATION_JSON_VALUE)
    @PreAuthorize("hasAuthority('SCOPE_payments:read')")
    ResponseEntity<JsonNode> receipt(@PathVariable String paymentId) {
        paymentId(paymentId);
        Caller c = Caller.current();
        JsonNode receipt = payments.receipt(c.tenantId(), c.requireCustomer(), paymentId, deviceOfSession());
        addWords(receipt.path("payment"));
        return noStore(receipt);
    }

    /** The same receipt as plain text, for the customer to keep or share. Only the customer's own facts, with the payee as {@code payments} names it: a person masked, a biller in full. */
    @GetMapping(value = "/{paymentId}/receipt", produces = MediaType.TEXT_PLAIN_VALUE)
    @PreAuthorize("hasAuthority('SCOPE_payments:read')")
    ResponseEntity<String> receiptText(@PathVariable String paymentId) {
        paymentId(paymentId);
        Caller c = Caller.current();
        JsonNode receipt = payments.receipt(c.tenantId(), c.requireCustomer(), paymentId, deviceOfSession());
        JsonNode p = receipt.path("payment");
        StringBuilder t = new StringBuilder("Payment receipt\n");
        line(t, "Reference", p.path("reference").asString(null));
        line(t, "Amount", p.path("amount").isMissingNode() ? null
                : p.path("amount").path("currency").asString() + " " + minor(p.path("amount").path("amountMinor").asLong()));
        line(t, "To", p.path("payeeName").asString(null));
        line(t, "Status", wording.lineFor(p.path("status").asString(), p.path("pending").asBoolean(false)).headline());
        line(t, "Payment id", p.path("paymentId").asString(null));
        line(t, "Bank reference", receipt.path("hubReference").asString(null));
        line(t, "Booked on", receipt.path("bookingDate").asString(null));
        return ResponseEntity.ok().header(HttpHeaders.CACHE_CONTROL, "no-store")
                .header(HttpHeaders.CONTENT_DISPOSITION, "attachment; filename=\"receipt-" + paymentId + ".txt\"")
                .contentType(MediaType.TEXT_PLAIN).body(t.toString());
    }

    private static String minor(long amountMinor) {
        return String.format(java.util.Locale.ROOT, "%d.%02d", amountMinor / 100, Math.abs(amountMinor % 100));
    }

    private static void line(StringBuilder t, String label, String value) {
        if (value != null && !value.isBlank()) {
            t.append(label).append(": ").append(value.replaceAll("[\\r\\n]+", " ")).append('\n');
        }
    }

    /**
     * Adds the bank's words to a payment: {@code progress} for where it stands, by its state and whether the hub reports it pending, and
     * {@code paymentTypeName} for a type the bank added by configuration (#682).
     */
    private void addWords(JsonNode payment) {
        if (payment instanceof ObjectNode o && o.hasNonNull("status")) {
            WordingProperties.Line line = wording.lineFor(o.get("status").asString(), o.path("pending").asBoolean(false));
            ObjectNode progress = o.putObject("progress");
            progress.put("headline", line.headline());
            progress.put("detail", line.detail());
            String name = methods.nameOfPaymentType(o.path("paymentType").asString(null));
            if (name != null) {
                o.put("paymentTypeName", name);
            }
        }
    }

    private static void paymentId(String v) {
        if (v == null || !PAYMENT_ID.matcher(v).matches()) {
            throw ProblemException.validation("paymentId", "is not a valid payment id");
        }
    }

    private static void id(String field, String v) {
        if (v == null || !ID.matcher(v).matches()) {
            throw ProblemException.validation(field, "is not a valid id");
        }
    }

    private static <T> ResponseEntity<T> noStore(T body) {
        return ResponseEntity.ok().header(HttpHeaders.CACHE_CONTROL, "no-store").body(body);
    }
}
