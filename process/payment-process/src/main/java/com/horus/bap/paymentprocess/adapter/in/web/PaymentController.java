package com.horus.bap.paymentprocess.adapter.in.web;

import com.horus.bap.commons.money.Money;
import com.horus.bap.commons.web.Caller;
import com.horus.bap.commons.web.IdempotentExecutor;
import com.horus.bap.commons.web.IdempotentExecutor.Result;
import com.horus.bap.commons.web.ProblemException;
import com.horus.bap.commons.web.ServiceTokenProvider;
import com.horus.bap.commons.web.TokenValidators;
import com.horus.bap.paymentprocess.application.service.PayeeNames;
import com.horus.bap.paymentprocess.application.service.StartTokenPolicy;
import com.horus.bap.paymentprocess.config.NewDeviceProperties;
import com.horus.bap.paymentprocess.application.service.StartTokenPolicy.Facts;
import com.horus.bap.paymentprocess.application.service.StartTokenPolicy.Verified;
import jakarta.servlet.http.HttpServletRequest;
import org.springframework.security.core.annotation.AuthenticationPrincipal;
import org.springframework.security.core.context.SecurityContextHolder;
import org.springframework.security.oauth2.jwt.Jwt;
import org.springframework.security.oauth2.server.resource.authentication.JwtAuthenticationToken;
import com.horus.bap.paymentprocess.adapter.in.web.Dtos.Accepted;
import com.horus.bap.paymentprocess.adapter.in.web.Dtos.CaseDto;
import com.horus.bap.paymentprocess.adapter.in.web.Dtos.CreditorAccount;
import com.horus.bap.paymentprocess.adapter.in.web.Dtos.PaymentCommand;
import com.horus.bap.paymentprocess.adapter.in.web.Dtos.CreditorRefDto;
import com.horus.bap.paymentprocess.adapter.in.web.Dtos.StepUpAccepted;
import com.horus.bap.paymentprocess.adapter.in.web.Dtos.StepUpCommand;
import com.horus.bap.paymentprocess.application.port.in.PaymentUseCase;
import com.horus.bap.paymentprocess.application.port.in.DuplicateAnswers;
import com.horus.bap.paymentprocess.application.port.in.StepUpTokens;
import com.horus.bap.paymentprocess.application.port.in.PaymentUseCase.StartPayment;
import com.horus.bap.paymentprocess.domain.model.ExternalCreditor;
import com.horus.bap.paymentprocess.domain.model.OverseasCreditor;
import java.nio.charset.StandardCharsets;
import org.springframework.http.ResponseEntity;
import org.springframework.security.access.prepost.PreAuthorize;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestHeader;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

/** Starts a payment and reads its case. The tenant and the customer come from the token only. */
@RestController
@RequestMapping("/process/v1/payments")
class PaymentController {

    private final com.horus.bap.paymentprocess.application.port.in.RequestKeyReads requestKeys;
    private final PaymentUseCase payments;
    private final IdempotentExecutor idempotent;
    private final StepUpTokens stepUps;
    private final StartTokenPolicy startTokens;
    private final DuplicateAnswers duplicates;
    private final NewDeviceProperties newDevice;
    private final com.horus.bap.paymentprocess.application.port.out.CallBackHolds holds;
    private final com.horus.bap.paymentprocess.application.port.out.BillReferenceCipher cipher;
    private final PayeeNames names;

    PaymentController(com.horus.bap.paymentprocess.application.port.in.RequestKeyReads requestKeys, PaymentUseCase payments, IdempotentExecutor idempotent, StepUpTokens stepUps, StartTokenPolicy startTokens,
                      NewDeviceProperties newDevice, DuplicateAnswers duplicates,
                      com.horus.bap.paymentprocess.application.port.out.CallBackHolds holds,
                      com.horus.bap.paymentprocess.application.port.out.BillReferenceCipher cipher, PayeeNames names) {
        this.names = names;
        this.requestKeys = requestKeys;
        this.holds = holds;
        this.cipher = cipher;
        this.duplicates = duplicates;
        this.newDevice = newDevice;
        this.payments = payments;
        this.idempotent = idempotent;
        this.stepUps = stepUps;
        this.startTokens = startTokens;
    }

    /** The customer's one-time step-up token for a payment waiting in PENDING_AUTH. The process hands it to payments. */
    @PostMapping("/{paymentId}/step-up")
    @PreAuthorize("hasAuthority('SCOPE_svc:payment.step-up')")
    ResponseEntity<StepUpAccepted> stepUp(@RequestHeader("Idempotency-Key") String key, @PathVariable String paymentId,
                                          @RequestHeader(value = "X-Device-Id", required = false) String namedDevice,
                                          @RequestBody StepUpCommand b) {
        if (b == null || b.stepUpToken() == null || b.stepUpToken().isBlank()) {
            throw ProblemException.validation("stepUpToken", "is required");
        }
        Caller caller = Caller.current();
        String customer = caller.requireCustomer();
        Result<StepUpAccepted> r = idempotent.execute(caller.tenantId(), "stepUp:" + customer + ":" + paymentId, key,
                // The token is part of the request, so another token under the same key is a mismatch; it is stored hashed only.
                sha256(b.stepUpToken()), 202, StepUpAccepted.class, () -> {
                    stepUps.submit(caller.tenantId(), customer, paymentId, b.stepUpToken(), deviceOf(namedDevice), "step-up:" + paymentId + ":" + key);
                    return new StepUpAccepted(paymentId);
                });
        ResponseEntity.BodyBuilder builder = ResponseEntity.status(r.status())
                .header("Location", "/process/v1/payments/" + paymentId);
        if (r.replay()) {
            builder.header("Idempotency-Replayed", "true");
        }
        return builder.body(r.body());
    }

    /**
     * The device of the customer's own token. A service that acts for the customer names it, as it names the customer: only a token that may
     * name a customer is believed.
     */
    private String deviceOf(String named) {
        if (!(SecurityContextHolder.getContext().getAuthentication() instanceof JwtAuthenticationToken auth)) {
            return null;
        }
        String claimed = auth.getToken().getClaimAsString(newDevice.deviceClaim());
        boolean onBehalf = auth.getAuthorities().stream().anyMatch(a -> Caller.ON_BEHALF_AUTHORITY.equals(a.getAuthority()));
        return claimed != null ? claimed : onBehalf ? named : null;
    }

    /**
     * The customer's answer to the repeat warning (#303): true sends the payment on, false ends it without sending anything. The customer
     * comes from the token. An answer is delivered once; a second one, or one after the time to answer, is {@code 409}.
     */
    @PostMapping("/{paymentId}/duplicate-answer")
    @PreAuthorize("hasAuthority('SCOPE_svc:payment.duplicate-answer')")
    ResponseEntity<Dtos.DuplicateAnswerAccepted> duplicateAnswer(@RequestHeader("Idempotency-Key") String key,
                                                                 @PathVariable String paymentId,
                                                                 @RequestBody Dtos.DuplicateAnswerCommand b) {
        if (b == null || b.confirmed() == null) {
            throw ProblemException.validation("confirmed", "is required");
        }
        Caller caller = Caller.current();
        String customer = caller.requireCustomer();
        Result<Dtos.DuplicateAnswerAccepted> r = idempotent.execute(caller.tenantId(), "duplicateAnswer:" + customer + ":" + paymentId,
                key, "confirmed=" + b.confirmed(), 202, Dtos.DuplicateAnswerAccepted.class, () -> {
                    duplicates.submit(caller.tenantId(), customer, paymentId, b.confirmed(), "duplicate:" + paymentId + ":" + key);
                    return new Dtos.DuplicateAnswerAccepted(paymentId);
                });
        ResponseEntity.BodyBuilder builder = ResponseEntity.status(r.status()).header("Location", "/process/v1/payments/" + paymentId);
        if (r.replay()) {
            builder.header("Idempotency-Replayed", "true");
        }
        return builder.body(r.body());
    }

    /** SHA-256 of the token as hex: the request fingerprint never holds the token and two tokens do not collide. */
    private static String sha256(String value) {
        try {
            return java.util.HexFormat.of().formatHex(java.security.MessageDigest.getInstance("SHA-256")
                    .digest(value.getBytes(StandardCharsets.UTF_8)));
        } catch (java.security.NoSuchAlgorithmException e) {
            throw new IllegalStateException(e);
        }
    }

    @PostMapping
    @PreAuthorize("hasAuthority('SCOPE_svc:payment.start')")
    ResponseEntity<Accepted> start(@RequestHeader("Idempotency-Key") String key, @RequestBody PaymentCommand b,
                                   @AuthenticationPrincipal Jwt token, HttpServletRequest request) {
        // First: the customer and tenant come from the exchanged token (ADR-0011); the token is single use even if the body is bad.
        Verified who = verifyStartToken(token, request);
        if (b == null || b.paymentType() == null || b.debtorAccountId() == null || b.instructedAmount() == null
                || b.instructedAmount().currency() == null) {
            throw ProblemException.validation("body", "paymentType, debtorAccountId and instructedAmount are required");
        }
        if (b.instructedAmount().amountMinor() <= 0) {
            throw ProblemException.validation("instructedAmount.amountMinor", "must be greater than zero");
        }
        String customer = who.customerId();
        String channel = limitChannel(b.channel());
        String remittance = b.remittanceInformation() == null ? null : b.remittanceInformation().unstructured();
        boolean overseas = b.creditorAccount() != null && b.creditorAccount().overseas();
        ExternalCreditor creditorAccount = overseas ? null : creditor(b.creditorAccount());
        OverseasCreditor overseasCreditor = overseas ? overseas(b) : null;
        Result<Accepted> r = idempotent.execute(who.tenantId(), com.horus.bap.paymentprocess.application.port.in.RequestKeyReads.START_OPERATION + customer, key,
                fingerprint(b, remittance, creditorAccount) + overseasFingerprint(who.tenantId(), overseasCreditor)
                        + (channel == null ? "" : "#channel=" + channel), 202, Accepted.class,
                () -> payments.prepare(new StartPayment(who.tenantId(), customer, b.paymentType(),
                        b.debtorAccountId(), b.creditorAccountId(), creditorAccount,
                        Money.ofMinor(b.instructedAmount().currency(), b.instructedAmount().amountMinor()), remittance, b.endToEndId(), b.payeeId(), b.proxyLookupId(), b.qrPayload(), channel, who.deviceId(), b.billerCode(), b.billReference(), schedule(b),
                        overseasCreditor)), prepared -> Accepted.of(payments.start(prepared)));
        ResponseEntity.BodyBuilder builder = ResponseEntity.status(r.status())
                .header("Location", "/process/v1/payments/" + r.body().paymentId());
        if (r.replay()) {
            builder.header("Idempotency-Replayed", "true");
        }
        return builder.body(r.body());
    }

    /**
     * The channel the payment came in on, for the bank's channel caps. The payment BFF derives it from the client of the customer's
     * token and sends it; a customer never names it (the BFF has no such field). It must be MOBILE or WEB. It is optional on the wire
     * so services deploy independently; payments treats a missing channel as the strictest channel cap.
     */
    static String limitChannel(String channel) {
        if (channel == null || channel.isBlank()) {
            return null;
        }
        String c = channel.trim().toUpperCase(java.util.Locale.ROOT);
        if (!LIMIT_CHANNELS.contains(c)) {
            throw ProblemException.validation("channel", "must be MOBILE or WEB");
        }
        return c;
    }

    private static final java.util.Set<String> LIMIT_CHANNELS = java.util.Set.of("MOBILE", "WEB");

    /** Checks 4 to 7 of ADR-0011. The headers are read only to refuse a disagreement; they never name the caller. */
    private Verified verifyStartToken(Jwt token, HttpServletRequest request) {
        try {
            return startTokens.verify(new Facts(token.getId(), token.getSubject(), token.getClaimAsString(TokenValidators.AUTHORIZED_PARTY),
                    token.getClaimAsString(Caller.TENANT_CLAIM), token.getClaimAsString(Caller.CUSTOMER_CLAIM), token.getIssuedAt(),
                    token.getExpiresAt(), request.getHeader(ServiceTokenProvider.TENANT_HEADER),
                    request.getHeader(ServiceTokenProvider.CUSTOMER_HEADER), token.getClaimAsString(newDevice.deviceClaim())));
        } catch (StartTokenPolicy.Refused e) {
            // One generic wording per status; the precise reason is in the audit only.
            throw e.status() == 401 ? new ProblemException(401, e.code(), "Unauthorized", "The token is not valid for this call.")
                    : new ProblemException(403, e.code(), "Forbidden", "The token does not allow this call.");
        }
    }

    /**
     * The overseas beneficiary with its quote (M6, #334, #335), trimmed and bounded; a value outside the limits answers 422
     * VALIDATION_FAILED. {@code creditorAccountId} is not read for this kind and must be absent. The customer, the tenant and the route
     * never come from here: the route is the payment type's own.
     */
    private static OverseasCreditor overseas(PaymentCommand b) {
        CreditorAccount to = b.creditorAccount();
        if (b.creditorAccountId() != null) {
            throw ProblemException.validation("creditorAccountId", "must be absent when creditorAccount.kind is OVERSEAS");
        }
        if (to.accountNumber() != null || to.bankCode() != null || to.name() != null) {
            throw ProblemException.validation("creditorAccount", "an overseas creditor names its beneficiary and bank in beneficiary and bank");
        }
        if (to.creditAmount() == null || to.creditAmount().currency() == null || to.creditAmount().amountMinor() <= 0) {
            throw ProblemException.validation("creditorAccount.creditAmount", "is required and must be greater than zero: what the beneficiary receives");
        }
        try {
            return OverseasCreditor.of(to.country(), to.beneficiary(), to.bank(), to.quoteId(),
                    Money.ofMinor(to.creditAmount().currency(), to.creditAmount().amountMinor()), to.chargeBearer(), to.purposeCode(),
                    to.proxyLookupId());
        } catch (OverseasCreditor.Invalid e) {
            throw ProblemException.validation("creditorAccount." + e.field(), e.getMessage());
        } catch (IllegalArgumentException e) {
            throw ProblemException.validation("creditorAccount.creditAmount", "is not a valid amount");
        }
    }

    /**
     * Everything of the overseas creditor, as a hash of a canonical form (sorted fields, length-prefixed values), so a replay with another
     * beneficiary, bank, country, quote, charge bearer or purpose under the same key is a mismatch, and the key row never holds the
     * beneficiary's account. The hash is keyed (HMAC-SHA-256 under a key derived from the service secret), so a low-entropy account
     * number cannot be guessed from the stored fingerprint. Empty for any other payment, so keys stored before this release still match.
     */
    String overseasFingerprint(String tenantId, OverseasCreditor o) {
        if (o == null) {
            return "";
        }
        StringBuilder sb = new StringBuilder();
        canonical(o.toMap(), sb);
        return "#overseas=" + cipher.fingerprint(tenantId, sb.toString());
    }

    private static void canonical(Object value, StringBuilder sb) {
        if (value instanceof java.util.Map<?, ?> m) {
            sb.append('{');
            new java.util.TreeMap<String, Object>(m.entrySet().stream().collect(java.util.stream.Collectors.toMap(
                    e -> String.valueOf(e.getKey()), java.util.Map.Entry::getValue))).forEach((k, v) -> {
                sb.append(k.length()).append(':').append(k).append('=');
                canonical(v, sb);
                sb.append(';');
            });
            sb.append('}');
        } else {
            String text = String.valueOf(value);
            sb.append(text.getBytes(StandardCharsets.UTF_8).length).append(':').append(text);
        }
    }

    /** The typed account at another bank, trimmed and bounded; a value outside the limits answers 422 VALIDATION_FAILED. */
    private ExternalCreditor creditor(CreditorAccount to) {
        if (to == null) {
            return null;
        }
        if (to.kind() != null && !"ACCOUNT".equals(to.kind())) {
            throw ProblemException.validation("creditorAccount.kind", "must be ACCOUNT or OVERSEAS");
        }
        try {
            if (names.ownBank(to.bankCode())) {
                return ExternalCreditor.unnamed(to.accountNumber(), to.bankCode()); // the bank reads the holder's name itself (#744)
            }
            return ExternalCreditor.of(to.accountNumber(), to.bankCode(), to.name());
        } catch (ExternalCreditor.Invalid e) {
            throw ProblemException.validation("creditorAccount." + e.field(), e.getMessage());
        }
    }

    /**
     * The request fingerprint of the idempotency key. An own-account body keeps its earlier "|"-joined form, so keys stored
     * before this release still match. A body with an account at another bank uses length-prefixed fields over the stored
     * (trimmed) values, so no field value can be read as part of another.
     */
    private static String fingerprint(PaymentCommand b, String remittance, ExternalCreditor to) {
        String base = fingerprintBase(b, remittance, to);
        String withPayee = b.payeeId() == null ? base : base + "#payee=" + b.payeeId();
        // The QR payload only enters the fingerprint as a hash, so the stored key row never holds it.
        String withProxy = b.proxyLookupId() == null && b.qrPayload() == null ? withPayee
                : withPayee + "#proxy=" + b.proxyLookupId() + "#qr=" + (b.qrPayload() == null ? "-" : sha256(b.qrPayload()));
        // The bill reference can be a card number: it enters the fingerprint as a hash only.
        withProxy = withProxy + scheduleFingerprint(b);
        return b.billerCode() == null && b.billReference() == null ? withProxy
                : withProxy + "#biller=" + b.billerCode() + "#ref=" + (b.billReference() == null ? "-" : sha256(b.billReference()));
    }

    /** A body that names no date and no repeat keeps its earlier fingerprint, so keys stored before this release still match. */
    private static String scheduleFingerprint(PaymentCommand b) {
        var r = b.schedule() == null ? null : b.schedule().recurrence();
        if (b.requestedExecutionDate() == null && r == null) {
            return "";
        }
        return "#on=" + b.requestedExecutionDate() + (r == null ? "" : "#every=" + r.frequency() + "/" + r.interval() + "/" + r.count()
                + "/" + r.endDate() + "/" + r.businessDayRule());
    }

    /** The schedule of a request; an occurrence of a plan is made by the process itself, never by a customer's request. */
    static com.horus.bap.paymentprocess.domain.model.ScheduleSpec schedule(PaymentCommand b) {
        var r = b.schedule() == null ? null : b.schedule().recurrence();
        if (b.requestedExecutionDate() == null && r == null) {
            return null;
        }
        if (r != null && (r.frequency() == null || r.frequency().isBlank())) {
            throw ProblemException.validation("schedule.recurrence.frequency", "is required");
        }
        if (r != null && r.endDate() != null && b.requestedExecutionDate() != null && r.endDate().isBefore(b.requestedExecutionDate())) {
            // Said now, while the customer is here (#740): the order is made later, and payments would refuse it then.
            throw ProblemException.validation("schedule.recurrence.endDate", "must not be before the first payment");
        }
        return new com.horus.bap.paymentprocess.domain.model.ScheduleSpec(b.requestedExecutionDate(), r == null ? null : r.frequency(),
                r == null ? null : r.interval(), r == null ? null : r.count(), r == null ? null : r.endDate(),
                r == null ? null : r.businessDayRule(), null, null);
    }

    private static String fingerprintBase(PaymentCommand b, String remittance, ExternalCreditor to) {
        if (to == null) {
            return String.join("|", b.paymentType(), b.debtorAccountId(), String.valueOf(b.creditorAccountId()),
                    b.instructedAmount().currency(), String.valueOf(b.instructedAmount().amountMinor()), String.valueOf(remittance),
                    String.valueOf(b.endToEndId()));
        }
        StringBuilder sb = new StringBuilder("v2");
        for (String field : new String[] {b.paymentType(), b.debtorAccountId(), b.creditorAccountId(), b.instructedAmount().currency(),
                String.valueOf(b.instructedAmount().amountMinor()), remittance, b.endToEndId(), to.accountNumber(), to.bankCode(),
                to.name()}) {
            sb.append(';');
            if (field == null) {
                sb.append("-1:");
            } else {
                sb.append(field.getBytes(StandardCharsets.UTF_8).length).append(':').append(field);
            }
        }
        return sb.toString();
    }

    /**
     * The creditor of the caller's own payment, unmasked, for the BFF to build the step-up binding that payments rebuilds from
     * the stored order. It is a service-to-service read (the customer comes from the verified header) and is never shown to the app.
     */
    @GetMapping("/{paymentId}/creditor")
    @PreAuthorize("hasAuthority('SCOPE_svc:payment.creditor.read')")
    CreditorRefDto creditor(@PathVariable String paymentId) {
        Caller caller = Caller.current();
        var c = payments.get(caller.tenantId(), caller.requireCustomer(), paymentId);
        // An overseas payment has no account to bind: the BFF gets the digest and the masked view in this one read, so the view the
        // customer confirms and the binding sent to iam come from the same snapshot. The digest is never on a case read.
        return new CreditorRefDto(c.creditorAccountId(), c.creditorBankCode(), c.proxyLookupId(), c.overseasCreditorRef(),
                Dtos.OverseasCreditorView.of(c), c.billerCode());
    }

    /** A customer holds a handful of payments at most; this only stops a runaway list. */
    private static final int MAX_HELD = 20;

    /**
     * The customer's own payments that are held for a call-back (#304, D-105), newest first, for the Home banner and the Activity row, and
     * those that wait for the customer to confirm, or were not confirmed in time (#716, D-155). The customer and tenant come from the token. Each carries the two times and nothing about why.
     */
    @GetMapping("/held")
    @PreAuthorize("hasAuthority('SCOPE_svc:payment.read')")
    Dtos.HeldPaymentList held() {
        Caller caller = Caller.current();
        String customer = caller.requireCustomer();
        return new Dtos.HeldPaymentList(holds.findHeld(caller.tenantId(), customer, MAX_HELD).stream()
                .map(h -> Dtos.HeldPaymentDto.of(payments.get(caller.tenantId(), customer, h.paymentId()), Dtos.HoldDto.of(h.hold())))
                .toList(), stepUps.toConfirm(caller.tenantId(), customer, MAX_HELD).stream()
                .map(w -> Dtos.PaymentToConfirmDto.of(payments.get(caller.tenantId(), customer, w.paymentId()), w)).toList());
    }

    /**
     * What became of a request key the app sent to start a payment, for an app that lost the answer. Always 200; the customer and the
     * tenant come from the token only, so another customer's key is NONE. It changes nothing and never frees or takes a key.
     */
    @GetMapping("/requests/{requestKey}")
    @PreAuthorize("hasAuthority('SCOPE_svc:payment.read')")
    ResponseEntity<Dtos.RequestState> requestState(@PathVariable String requestKey) {
        Caller caller = Caller.current();
        var answer = requestKeys.read(caller.tenantId(), caller.requireCustomer(), requestKey);
        return ResponseEntity.ok().header("Cache-Control", "no-store").body(new Dtos.RequestState(answer.state().name(), answer.paymentId()));
    }

    @GetMapping("/{paymentId}")
    @PreAuthorize("hasAuthority('SCOPE_svc:payment.read')")
    CaseDto get(@PathVariable String paymentId) {
        Caller caller = Caller.current();
        var found = payments.get(caller.tenantId(), caller.customerId(), paymentId);
        boolean awaiting = found.status() == com.horus.bap.paymentprocess.domain.model.CaseStatus.PENDING
                && stepUps.awaitingConfirmation(caller.tenantId(), paymentId);
        var requirement = awaiting ? stepUps.requirement(caller.tenantId(), paymentId).map(r -> new Dtos.AuthenticationDto(r.kind(), r.reasonCode()))
                .orElse(null) : null;
        var duplicate = found.status() == com.horus.bap.paymentprocess.domain.model.CaseStatus.PENDING && !awaiting
                ? duplicates.waiting(caller.tenantId(), paymentId).map(Dtos.DuplicateDto::of).orElse(null) : null;
        var hold = found.status() == com.horus.bap.paymentprocess.domain.model.CaseStatus.PENDING
                ? holds.find(caller.tenantId(), paymentId).filter(h -> "HELD".equals(h.status())).map(Dtos.HoldDto::of).orElse(null) : null;
        CaseDto view = CaseDto.of(found, awaiting, requirement, duplicate, hold);
        boolean undecided = "PENDING".equals(view.status()) && view.scheduledFor() != null && found.schedule().occurrence() == null
                && stepUps.stillToDecide(caller.tenantId(), paymentId, found.createdAt());
        return undecided ? view.withoutScheduledFor() : view;
    }
}
