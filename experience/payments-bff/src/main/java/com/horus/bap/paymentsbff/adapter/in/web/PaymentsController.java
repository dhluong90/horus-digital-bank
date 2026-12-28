package com.horus.bap.paymentsbff.adapter.in.web;

import com.horus.bap.commons.money.Money;
import com.horus.bap.commons.web.Caller;
import com.horus.bap.commons.web.ProblemException;
import com.horus.bap.paymentsbff.adapter.in.web.Dtos.CreditorAccountDto;
import com.horus.bap.paymentsbff.adapter.in.web.Dtos.PaymentAccepted;
import com.horus.bap.paymentsbff.adapter.in.web.Dtos.PaymentRequest;
import com.horus.bap.paymentsbff.adapter.in.web.Dtos.Status;
import com.horus.bap.paymentsbff.application.port.in.PaymentsUseCase;
import com.horus.bap.paymentsbff.application.port.out.PaymentProcess;
import com.horus.bap.paymentsbff.application.port.out.PaymentProcess.Creditor;
import com.horus.bap.paymentsbff.application.port.out.PaymentProcess.Refused;
import com.horus.bap.paymentsbff.domain.model.RefusalWording;
import com.horus.bap.paymentsbff.application.port.out.PaymentProcess.Start;
import com.horus.bap.paymentsbff.application.port.out.PaymentProcess.Started;
import com.horus.bap.paymentsbff.domain.model.PaymentStatus;
import org.springframework.http.ResponseEntity;
import org.springframework.security.access.prepost.PreAuthorize;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestHeader;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

@RestController
@RequestMapping("/v1/payments")
class PaymentsController {

    private static final int RETRY_AFTER_SECONDS = 1;
    /** The limits of {@code CreditorAccount} in api/openapi.yaml. */
    private static final int MAX_ACCOUNT_NUMBER = 34;
    private static final int MAX_BANK_CODE = 11;
    private static final int MAX_NAME = 140;

    private final java.util.Set<String> proxyTypes;
    private final com.horus.bap.paymentsbff.config.MethodsProperties methods;
    private final com.horus.bap.paymentsbff.config.DeviceProperties device;
    private final PaymentsUseCase payments;
    private final com.horus.bap.paymentsbff.application.port.in.ScheduledPaymentsUseCase scheduled;

    PaymentsController(PaymentsUseCase payments, com.horus.bap.paymentsbff.application.port.in.ScheduledPaymentsUseCase scheduled,
                       com.horus.bap.paymentsbff.config.MethodsProperties methods, com.horus.bap.paymentsbff.config.DeviceProperties device) {
        this.device = device;
        this.proxyTypes = methods.proxyTypes();
        this.methods = methods;
        this.payments = payments;
        this.scheduled = scheduled;
    }

    @PostMapping
    @PreAuthorize("hasAuthority('SCOPE_payments:write')")
    ResponseEntity<PaymentAccepted> send(@RequestHeader("Idempotency-Key") String key, @RequestBody PaymentRequest b) {
        if (b == null || b.type() == null || b.fromAccountId() == null || b.amount() == null || b.amount().currency() == null) {
            throw ProblemException.validation("body", "type, fromAccountId and amount are required");
        }
        // A type the bank has not configured is refused first, whatever else the body carries, so the answer matches the contract (#340).
        if (!methods.isKnownType(b.type())) {
            throw new Refused(422, "PAYMENT_TYPE_UNSUPPORTED", "This payment type is not supported.");
        }
        if (b.amount().amountMinor() <= 0) {
            throw ProblemException.validation("amount.amountMinor", "must be greater than zero");
        }
        Creditor creditor = null;
        if ("SG_FAST_ACCOUNT".equals(b.type())) {
            CreditorAccountDto c = b.creditorAccount();
            if (c != null && (c.overseasKind() || c.hasOverseasFields())) {
                throw ProblemException.validation("creditorAccount.kind", "a beneficiary abroad applies to a payment abroad only");
            }
            if (b.toAccountId() != null || c == null || blank(c.accountNumber()) || blank(c.bankCode()) || blank(c.name())) {
                throw ProblemException.validation("creditorAccount", "send creditorAccount (accountNumber, bankCode, name) and no toAccountId");
            }
            if (c.accountNumber().length() > MAX_ACCOUNT_NUMBER || c.bankCode().length() > MAX_BANK_CODE || c.name().length() > MAX_NAME) {
                throw ProblemException.validation("creditorAccount", "accountNumber up to " + MAX_ACCOUNT_NUMBER + ", bankCode up to "
                        + MAX_BANK_CODE + " and name up to " + MAX_NAME + " characters");
            }
            creditor = new Creditor(c.accountNumber(), c.bankCode(), c.name());
        } else if (PaymentStatus.isOverseas(b.type())) {
            creditor = overseasCreditor(b);
        } else if ("PAYNOW_PROXY".equals(b.type()) || "SGQR".equals(b.type()) || proxyTypes.contains(b.type())) {
            boolean qr = "SGQR".equals(b.type());
            if (blank(b.lookupId()) || b.toAccountId() != null || b.creditorAccount() != null || qr && b.payeeId() != null || blank(b.qrPayload()) != !qr) {
                throw ProblemException.validation("lookupId", qr ? "send lookupId and qrPayload from the scanned QR, and no account or payeeId"
                        : "send lookupId from the name check, and no account or qrPayload");
            }
        } else if ("BILL".equals(b.type())) {
            if (blank(b.billerCode()) || blank(b.billReference()) || b.toAccountId() != null || b.creditorAccount() != null || b.payeeId() != null
                    || b.lookupId() != null || b.qrPayload() != null) {
                throw ProblemException.validation("billerCode", "send billerCode and billReference, and no account");
            }
        } else {
            if (b.billerCode() != null || b.billReference() != null) {
                throw ProblemException.validation("billerCode", "a biller applies to a bill payment only");
            }
            if (b.lookupId() != null || b.qrPayload() != null) {
                throw ProblemException.validation("lookupId", "a name check applies to a PayNow or QR payment only");
            }
            if (b.payeeId() != null) {
                throw ProblemException.validation("payeeId", "a saved payee applies to a payment to an account or a PayNow payment only");
            }
            if (b.toAccountId() == null || b.creditorAccount() != null) {
                throw ProblemException.validation("toAccountId", "send toAccountId and no creditorAccount");
            }
            if (b.fromAccountId().equals(b.toAccountId())) {
                throw new ProblemException(422, "SAME_ACCOUNT", "Unprocessable", "Choose two different accounts.");
            }
        }
        Caller caller = Caller.current();
        Started s;
        try {
            s = payments.send(caller.tenantId(), caller.requireCustomer(), key,
                    new Start(b.type(), b.fromAccountId(), b.toAccountId(), creditor, Money.ofMinor(b.amount().currency(), b.amount().amountMinor()),
                            b.reference(), b.payeeId(), b.lookupId(), b.qrPayload(), b.billerCode(), b.billReference(), b.requestedExecutionDate(),
                            recurrence(b)));
        } catch (Refused e) {
            // The refusal is told in the BFF's own words only: the upstream detail and any code without fixed wording never reach the client.
            if (RefusalWording.isBffOwned(e.code())) {
                throw new Refused(e.status(), e.code(), e.getMessage(), e.retryAfterSeconds());
            }
            String contract = RefusalWording.contractWording(e.code()).orElse(null);
            if (contract != null) {
                throw new Refused(e.status(), e.code(), contract, e.retryAfterSeconds());
            }
            throw new Refused(e.status(), RefusalWording.publicCode(e.code()), RefusalWording.forCustomer(e.code()), e.retryAfterSeconds());
        }
        ResponseEntity.BodyBuilder out = ResponseEntity.accepted().header("Location", "/v1/payments/" + s.paymentId());
        if (s.replay()) {
            out.header("Idempotency-Replayed", "true");
        }
        return out.body(new PaymentAccepted(s.paymentId(), s.status().name()));
    }

    /**
     * A payment abroad (M6): the creditor is a beneficiary abroad and nothing else names one. Only the shape is checked here; the corridor,
     * the purposes, the quote and the screening are decided downstream, and the beneficiary is passed on as typed.
     */
    private static Creditor overseasCreditor(PaymentRequest b) {
        CreditorAccountDto c = b.creditorAccount();
        if (c == null || !c.overseasKind()) {
            throw ProblemException.validation("creditorAccount.kind", "a payment abroad needs a creditorAccount of kind OVERSEAS");
        }
        if (b.toAccountId() != null || b.payeeId() != null || b.lookupId() != null || b.qrPayload() != null || b.billerCode() != null
                || b.billReference() != null) {
            throw ProblemException.validation("creditorAccount", "send the beneficiary in creditorAccount and nothing else that names one");
        }
        if (c.accountNumber() != null || c.bankCode() != null || c.name() != null) {
            throw ProblemException.validation("creditorAccount", "a beneficiary abroad has no accountNumber, bankCode or name of its own; send them in beneficiary");
        }
        if (blank(c.country()) || c.beneficiary() == null || c.beneficiary().isEmpty() || blank(c.quoteId()) || c.creditAmount() == null
                || blank(c.creditAmount().currency())) {
            throw ProblemException.validation("creditorAccount", "send country, beneficiary, quoteId and creditAmount");
        }
        requireBounded("creditorAccount.beneficiary", c.beneficiary());
        if (c.bank() != null) {
            requireBounded("creditorAccount.bank", c.bank());
        }
        if (c.creditAmount().amountMinor() <= 0) {
            throw ProblemException.validation("creditorAccount.creditAmount.amountMinor", "must be greater than zero");
        }
        return new Creditor(null, null, null, new PaymentProcess.Overseas(c.country(), c.beneficiary(), c.bank(), c.quoteId(),
                Money.ofMinor(c.creditAmount().currency(), c.creditAmount().amountMinor()), c.chargeBearer(), c.purposeCode(), c.proxyLookupId()));
    }

    private static final int MAX_KEYS = 16;
    private static final int MAX_DEPTH = 3;
    private static final int MAX_NODES = 64;
    private static final int MAX_TEXT = 256;

    /** The beneficiary and the bank are passed on as typed, so their size is bounded here: keys, nesting, total nodes and text length. 400 if exceeded. */
    private static void requireBounded(String field, java.util.Map<String, Object> map) {
        if (map.size() > MAX_KEYS || !bounded(map, 1, new int[] {0})) {
            throw new com.horus.bap.commons.web.ProblemException(400, "VALIDATION_FAILED", "Malformed request",
                    field + " is too large or nested too deeply.", java.util.List.of(new com.horus.bap.commons.web.ProblemBody.Violation(field, "INVALID",
                            "at most " + MAX_KEYS + " keys, " + MAX_DEPTH + " levels, " + MAX_NODES + " values and " + MAX_TEXT + " characters per text")));
        }
    }

    private static boolean bounded(Object v, int depth, int[] nodes) {
        if (depth > MAX_DEPTH || ++nodes[0] > MAX_NODES) {
            return false;
        }
        if (v instanceof java.util.Map<?, ?> m) {
            return m.size() <= MAX_KEYS && m.entrySet().stream().allMatch(e -> String.valueOf(e.getKey()).length() <= MAX_TEXT && bounded(e.getValue(), depth + 1, nodes));
        }
        if (v instanceof java.util.Collection<?> l) {
            return l.stream().allMatch(x -> bounded(x, depth + 1, nodes));
        }
        return !(v instanceof CharSequence t) || t.length() <= MAX_TEXT;
    }

    /** The repeat of a request. The frequency and the bounds are checked here; whether the type may repeat, and the dates, are payments' to decide. */
    private static com.horus.bap.paymentsbff.application.port.out.PaymentProcess.Recurrence recurrence(PaymentRequest b) {
        var r = b.recurrence();
        if (r == null) {
            return null;
        }
        if (blank(r.frequency()) || r.interval() != null && (r.interval() < 1 || r.interval() > 12)
                || r.count() != null && (r.count() < 1 || r.count() > 999) || r.count() != null && r.endDate() != null) {
            throw ProblemException.validation("recurrence", "send a frequency, an interval from 1 to 12, and a count or an end date, not both");
        }
        if (b.requestedExecutionDate() == null) {
            throw ProblemException.validation("requestedExecutionDate", "a repeating payment needs the date of its first payment");
        }
        return new com.horus.bap.paymentsbff.application.port.out.PaymentProcess.Recurrence(r.frequency(), r.interval(), r.count(),
                r.endDate(), r.businessDayRule());
    }

    record StepUpTokenRequest(String stepUpToken) {
        /** The token is one-time and never printed. */
        @Override
        public String toString() {
            return "StepUpTokenRequest[stepUpToken=****]";
        }
    }

    /** The "Confirm it's you" approval reaches the payment: the token goes to the process, which has payments spend it. */
    @PostMapping("/{paymentId}/step-up")
    @PreAuthorize("hasAuthority('SCOPE_payments:write')")
    ResponseEntity<PaymentAccepted> stepUp(@RequestHeader("Idempotency-Key") String key, @PathVariable String paymentId,
                                           @RequestBody StepUpTokenRequest b) {
        if (b == null || blank(b.stepUpToken())) {
            throw ProblemException.validation("stepUpToken", "is required");
        }
        Caller caller = Caller.current();
        payments.sendStepUp(caller.tenantId(), caller.requireCustomer(), key, paymentId, b.stepUpToken(), device.ofSession());
        return ResponseEntity.accepted().header("Location", "/v1/payments/" + paymentId).body(new PaymentAccepted(paymentId, "PENDING"));
    }

    record DuplicateAnswerRequest(Boolean confirmed) {
    }

    /**
     * The customer's answer to the repeat-payment warning (screens 20 and 21): send it again or do not. The customer comes from the
     * token; another customer's payment is 404 and a second answer is 409. The key is passed on, so a replay returns the stored result.
     */
    @PostMapping("/{paymentId}/duplicate-answer")
    @PreAuthorize("hasAuthority('SCOPE_payments:write')")
    ResponseEntity<PaymentAccepted> duplicateAnswer(@RequestHeader("Idempotency-Key") String key, @PathVariable String paymentId,
                                                    @RequestBody DuplicateAnswerRequest b) {
        if (b == null || b.confirmed() == null) {
            throw ProblemException.validation("confirmed", "is required");
        }
        Caller caller = Caller.current();
        payments.answerDuplicate(caller.tenantId(), caller.requireCustomer(), key, paymentId, b.confirmed());
        return ResponseEntity.accepted().header("Location", "/v1/payments/" + paymentId).body(new PaymentAccepted(paymentId, "PENDING"));
    }

    private static boolean blank(String v) {
        return v == null || v.isBlank();
    }

    /**
     * The customer's own payments held for a call-back, newest first (screens 26 and 27), and those that wait
     * for the customer to confirm or were not confirmed in time (#716). The customer comes from the token only; the
     * words say that the bank will cancel the payment if it cannot reach the customer, and nothing about why (D-105).
     */
    @GetMapping("/held")
    @PreAuthorize("hasAuthority('SCOPE_payments:read')")
    Dtos.HeldPaymentList held() {
        Caller caller = Caller.current();
        return Dtos.HeldPaymentList.of(payments.held(caller.tenantId(), caller.requireCustomer()));
    }

    /**
     * What became of the request key the app sent to start a payment, for an app that lost the answer. Always 200 and never cached;
     * the customer and the tenant are the token's, so another customer's key is NONE. An error means "not known yet".
     */
    @GetMapping("/requests/{requestKey}")
    @PreAuthorize("hasAuthority('SCOPE_payments:read')")
    ResponseEntity<Dtos.RequestState> requestState(@PathVariable String requestKey) {
        Caller caller = Caller.current();
        PaymentProcess.RequestKeyRead r = payments.requestKey(caller.tenantId(), caller.requireCustomer(), requestKey);
        return ResponseEntity.ok().header("Cache-Control", "no-store").body(new Dtos.RequestState(r.state().name(), r.paymentId()));
    }

    @GetMapping("/{paymentId}")
    @PreAuthorize("hasAuthority('SCOPE_payments:read')")
    ResponseEntity<Status> get(@PathVariable String paymentId) {
        Caller caller = Caller.current();
        PaymentStatus s = payments.status(caller.tenantId(), caller.requireCustomer(), paymentId)
                .orElseThrow(() -> ProblemException.notFound("PAYMENT_NOT_FOUND", "No payment " + paymentId + " for you."));
        ResponseEntity.BodyBuilder out = ResponseEntity.ok();
        if (!s.terminal()) {
            out.header("Retry-After", String.valueOf(RETRY_AFTER_SECONDS));
        }
        Status body = Status.of(s);
        if (s.scheduledFor() != null && !s.terminal()) {
            // The day the payment runs is the order's, after the calendar moved it; payments' answer is kept only for the session's customer.
            body = body.withRunsOn(scheduled.runsOn(caller.tenantId(), caller.requireCustomer(), paymentId).orElse(null));
        }
        return out.body(body);
    }
}
