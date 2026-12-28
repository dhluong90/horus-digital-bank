package com.horus.bap.payments.adapter.in.web;

import com.horus.bap.commons.money.Money;
import com.horus.bap.commons.web.Caller;
import com.horus.bap.commons.web.Correlation;
import com.horus.bap.commons.web.Idempotency;
import com.horus.bap.commons.web.IdempotentExecutor;
import com.horus.bap.commons.web.IdempotentExecutor.Result;
import com.horus.bap.commons.web.ProblemException;
import com.horus.bap.payments.adapter.in.web.OrderV2Dtos.AuthoriseV2;
import com.horus.bap.payments.adapter.in.web.OrderV2Dtos.BlockV2;
import com.horus.bap.payments.adapter.in.web.OrderV2Dtos.CancelV2;
import com.horus.bap.payments.adapter.in.web.OrderV2Dtos.CreateV2;
import com.horus.bap.payments.adapter.in.web.OrderV2Dtos.OrderPageV2;
import com.horus.bap.payments.adapter.in.web.OrderV2Dtos.OrderV2Dto;
import com.horus.bap.payments.adapter.in.web.OrderV2Dtos.RejectV2;
import com.horus.bap.payments.adapter.in.web.OrderV2Dtos.RequestAuthorisationV2;
import com.horus.bap.payments.adapter.in.web.OrderV2Dtos.ResolveV2;
import com.horus.bap.payments.adapter.in.web.OrderV2Dtos.ReviewV2;
import com.horus.bap.payments.adapter.in.web.OrderV2Dtos.SignV2;
import com.horus.bap.payments.adapter.in.web.OrderV2Dtos.ValidateV2;
import com.horus.bap.payments.application.port.in.HeldPaymentTimes;
import com.horus.bap.payments.application.port.in.OrderV2UseCase;
import com.horus.bap.payments.application.port.in.OrderV2UseCase.Step;
import com.horus.bap.payments.application.port.in.OrderV2UseCase.Transition;
import com.horus.bap.payments.domain.model.v2.BusinessCalendar;
import com.horus.bap.payments.domain.model.v2.OrderStateV2;
import com.horus.bap.payments.domain.model.v2.PaymentOrderV2;
import com.horus.bap.payments.domain.model.v2.Recurrence;
import java.time.LocalDate;
import java.util.Map;
import java.util.Arrays;
import java.util.List;
import java.util.UUID;
import java.util.function.Supplier;
import java.util.regex.Pattern;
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
import tools.jackson.databind.ObjectMapper;

/**
 * Payment Order v2 (api/openapi.yaml, payment-orders-v2). Called by the Process layer with a service token. Every POST is
 * idempotent on its key; the hub operations (and authorise, which may place a core hold) store their answer after the
 * outside call, never inside one transaction with it.
 */
@RestController
@RequestMapping("/api/v2/payment-orders")
class OrderV2Controller {

    private static final String WRITE = "hasAnyAuthority('SCOPE_payments:write', 'SCOPE_svc:payments.write')";
    private static final String READ = "hasAnyAuthority('SCOPE_payments:read', 'SCOPE_svc:payments.read')";
    /** The channel BFF's customer-facing scopes, with ownership enforced in the method (#317). */
    private static final String CUSTOMER_READ = CustomerAccess.READ;
    private static final String CUSTOMER_WRITE = CustomerAccess.WRITE;
    private static final Pattern PAYMENT_ID = Pattern.compile("^pmt_[0-9A-Z]{26}$");
    private static final Pattern RESERVATION_ID = Pattern.compile("^lim_[0-9A-Z]{26}$");

    private final OrderV2UseCase orders;
    private final IdempotentExecutor idempotent;
    private final Idempotency idempotency;
    private final ObjectMapper json;
    private final com.horus.bap.payments.application.port.in.HeldPaymentUseCase heldDecisions;
    private final org.springframework.beans.factory.ObjectProvider<HeldPaymentTimes> holdTimes;

    OrderV2Controller(OrderV2UseCase orders, IdempotentExecutor idempotent, Idempotency idempotency, ObjectMapper json,
                      com.horus.bap.payments.application.port.in.HeldPaymentUseCase heldDecisions,
                      org.springframework.beans.factory.ObjectProvider<HeldPaymentTimes> holdTimes) {
        this.heldDecisions = heldDecisions;
        this.orders = orders;
        this.holdTimes = holdTimes;
        this.idempotent = idempotent;
        this.idempotency = idempotency;
        this.json = json;
    }

    @PostMapping
    @PreAuthorize(WRITE)
    ResponseEntity<OrderV2Dto> create(@RequestHeader("Idempotency-Key") String key, @RequestBody CreateV2 b) {
        validate(b);
        Caller caller = Caller.current();
        String debtorName = b.debtorAccount().name();
        var command = new OrderV2UseCase.Create(caller.tenantId(), b.paymentId(), b.paymentType(), b.partyId(), b.payeeId(),
                b.debtorAccount().accountId(), debtorName, Money.ofMinor(b.amount().currency(), b.amount().amountMinor()), b.creditor(),
                b.remittance() == null ? null : b.remittance().unstructured(),
                b.remittance() == null ? null : b.remittance().creditorReference(), b.uetr(), b.endToEndId(),
                b.requestedExecutionDate(), schedule(b.schedule()), Correlation.current());
        // The biller is read before the transaction opens: the directory may call the processor, and that call must hold no connection.
        var resolved = orders.resolve(command);
        return answer(idempotent.execute(caller.tenantId(), "createOrderV2", key, "create|" + json.writeValueAsString(b), 201,
                OrderV2Dto.class, () -> OrderV2Dto.of(orders.create(resolved))));
    }

    @GetMapping
    @PreAuthorize(READ)
    OrderPageV2 list(@RequestParam String partyId, @RequestParam(required = false) String status,
                     @RequestParam(required = false) String cursor, @RequestParam(defaultValue = "20") int limit) {
        if (limit < 1 || limit > 100) {
            throw ProblemException.validation("limit", "must be between 1 and 100");
        }
        List<OrderStateV2> states;
        try {
            states = status == null || status.isBlank() ? List.of()
                    : Arrays.stream(status.split(",")).map(String::trim).map(OrderStateV2::valueOf).toList();
        } catch (IllegalArgumentException e) {
            throw ProblemException.validation("status", "unknown state");
        }
        var page = orders.page(Caller.current().tenantId(), partyId, states, cursor, limit);
        return new OrderPageV2(page.data().stream().map(OrderV2Dto::of).toList(), page.nextCursor(), page.nextCursor() != null);
    }

    @GetMapping("/{paymentId}")
    @PreAuthorize(CUSTOMER_READ)
    OrderV2Dto get(@PathVariable String paymentId) {
        var view = orders.get(Caller.current().tenantId(), paymentId);
        if (!CustomerAccess.mayRead(view.order().partyId())) {
            throw ProblemException.notFound("PAYMENT_NOT_FOUND", "Payment not found."); // another customer's order looks like no order
        }
        OrderV2Dto dto = OrderV2Dto.of(view);
        HeldPaymentTimes times = holdTimes.getIfAvailable();
        PaymentOrderV2 o = view.order();
        // The end of a hold for a check is for services: payments:read is also held by the customer apps (D-120, D-137).
        if (times != null && o.status() == OrderStateV2.PENDING_REVIEW && CustomerAccess.serviceReader()) {
            dto = dto.withHoldEndsAt(times.holdOf(o.tenantId(), o.paymentId(), o.updatedAt()).endsAt());
        }
        // When the accepted rate ends matters to the service that waits for the customer; a customer app already has it from the quote.
        if (CustomerAccess.serviceReader()) {
            dto = dto.withValidUntil(orders.rateEndsAt(o).orElse(null));
        }
        return dto;
    }

    @PostMapping("/{paymentId}:activate")
    @PreAuthorize(WRITE)
    ResponseEntity<OrderV2Dto> activate(@PathVariable String paymentId, @RequestHeader("Idempotency-Key") String key) {
        return step(paymentId, key, "activate", Transition.of(Step.ACTIVATE));
    }

    /** The customer cancels an order that is still SCHEDULED. The caller names the customer; any other customer's order answers 404. */
    @PostMapping("/{paymentId}:cancel")
    @PreAuthorize(CUSTOMER_WRITE)
    ResponseEntity<OrderV2Dto> cancel(@PathVariable String paymentId, @RequestHeader("Idempotency-Key") String key,
                                      @RequestBody CancelV2 b) {
        require(b != null && b.partyId() != null && !b.partyId().isBlank(), "partyId");
        CustomerAccess.requireOwnParty(b.partyId());
        Caller caller = Caller.current();
        return answer(idempotent.execute(caller.tenantId(), "cancelOrderV2", key, "cancel|" + paymentId + "|" + b.partyId(), 200,
                OrderV2Dto.class, () -> OrderV2Dto.of(orders.cancel(caller.tenantId(), paymentId, b.partyId(), Correlation.current()))));
    }

    @PostMapping("/{paymentId}:validate")
    @PreAuthorize(WRITE)
    ResponseEntity<OrderV2Dto> validateOrder(@PathVariable String paymentId, @RequestHeader("Idempotency-Key") String key,
                                             @RequestBody(required = false) ValidateV2 b) {
        String name = b == null ? null : b.creditorDisplayName();
        return step(paymentId, key, "validate|" + name, new Transition(Step.VALIDATE, null, null, name));
    }

    @PostMapping("/{paymentId}:hold-for-review")
    @PreAuthorize(WRITE)
    ResponseEntity<OrderV2Dto> holdForReview(@PathVariable String paymentId, @RequestHeader("Idempotency-Key") String key,
                                             @RequestBody ReviewV2 b) {
        require(b != null && b.reviewCaseId() != null, "reviewCaseId");
        boolean waits = Boolean.TRUE.equals(b.waitsForDecision());
        return step(paymentId, key, "hold|" + b.reviewCaseId() + (waits ? "|waitsForDecision" : ""), Transition.hold(waits));
    }

    @PostMapping("/{paymentId}:clear-review")
    @PreAuthorize(WRITE)
    ResponseEntity<OrderV2Dto> clearReview(@PathVariable String paymentId, @RequestHeader("Idempotency-Key") String key) {
        // The body is not read: whatever it holds, the answer is the same and the call is recorded.
        // A held payment is released only by two people (#676, D-149): this route changes nothing and answers 409, recorded and logged.
        Caller caller = Caller.current();
        heldDecisions.refuseOldRelease(caller.tenantId(), paymentId, caller.subject());
        throw new IllegalStateException("unreachable");
    }

    @PostMapping("/{paymentId}:block")
    @PreAuthorize(WRITE)
    ResponseEntity<OrderV2Dto> block(@PathVariable String paymentId, @RequestHeader("Idempotency-Key") String key,
                                     @RequestBody BlockV2 b) {
        require(b != null && b.reasonCode() != null, "reasonCode");
        boolean onlyIfHeld = Boolean.TRUE.equals(b.onlyIfHeld());
        return step(paymentId, key, "block|" + b.reasonCode() + (onlyIfHeld ? "|onlyIfHeld" : ""),
                Transition.block(b.reasonCode(), onlyIfHeld));
    }

    @PostMapping("/{paymentId}:request-authorisation")
    @PreAuthorize(WRITE)
    ResponseEntity<OrderV2Dto> requestAuthorisation(@PathVariable String paymentId, @RequestHeader("Idempotency-Key") String key,
                                                    @RequestBody(required = false) RequestAuthorisationV2 b) {
        String reservation = b == null ? null : b.limitReservationId();
        if (reservation != null && !RESERVATION_ID.matcher(reservation).matches()) {
            throw ProblemException.validation("limitReservationId", "must match ^lim_[0-9A-Z]{26}$");
        }
        return step(paymentId, key, "request-auth" + (reservation == null ? "" : "|" + reservation),
                Transition.requestAuthorisation(reservation));
    }

    /**
     * Spends the customer's step-up at iam and signs (#381). Idempotent on the key with the iam call outside any transaction; a
     * replay answers the first result without a second call to iam.
     */
    @PostMapping("/{paymentId}:sign")
    @PreAuthorize(WRITE)
    ResponseEntity<OrderV2Dto> sign(@PathVariable String paymentId, @RequestHeader("Idempotency-Key") String key,
                                    @RequestBody SignV2 b) {
        require(b != null && b.stepUpToken() != null && !b.stepUpToken().isBlank(), "stepUpToken");
        if (b.stepUpToken().length() > 100) {
            throw ProblemException.validation("stepUpToken", "must be at most 100 characters");
        }
        String tenant = Caller.current().tenantId();
        String correlation = Correlation.current();
        // The token is not stored: the fingerprint holds only a SHA-256 of it (a 256-bit random value).
        return outside(tenant, "signOrderV2", key, "sign|" + paymentId + "|" + Idempotency.hash(b.stepUpToken()),
                () -> OrderV2Dto.of(orders.sign(tenant, paymentId, b.stepUpToken(), key, correlation)));
    }

    @PostMapping("/{paymentId}:expire")
    @PreAuthorize(WRITE)
    ResponseEntity<OrderV2Dto> expire(@PathVariable String paymentId, @RequestHeader("Idempotency-Key") String key) {
        return step(paymentId, key, "expire", Transition.of(Step.EXPIRE));
    }

    @PostMapping("/{paymentId}:reject")
    @PreAuthorize(WRITE)
    ResponseEntity<OrderV2Dto> reject(@PathVariable String paymentId, @RequestHeader("Idempotency-Key") String key,
                                      @RequestBody RejectV2 b) {
        require(b != null && b.reasonCode() != null && b.reasonMessage() != null, "reasonCode");
        return step(paymentId, key, "reject|" + b.reasonCode() + "|" + b.reasonMessage(),
                new Transition(Step.REJECT, b.reasonCode(), b.reasonMessage(), null));
    }

    @PostMapping("/{paymentId}:authorise")
    @PreAuthorize(WRITE)
    ResponseEntity<OrderV2Dto> authorise(@PathVariable String paymentId, @RequestHeader("Idempotency-Key") String key,
                                         @RequestBody AuthoriseV2 b) {
        require(b != null && b.limitReservationId() != null, "limitReservationId");
        if (!RESERVATION_ID.matcher(b.limitReservationId()).matches()) {
            throw ProblemException.validation("limitReservationId", "must match ^lim_[0-9A-Z]{26}$");
        }
        String tenant = Caller.current().tenantId();
        String correlation = Correlation.current();
        return outside(tenant, "authoriseOrderV2", key, "authorise|" + paymentId + "|" + b.limitReservationId() + "|" + b.holdReference(),
                () -> OrderV2Dto.of(orders.authorise(tenant, paymentId, b.limitReservationId(), b.holdReference(), correlation)));
    }

    @PostMapping("/{paymentId}:submit-to-hub")
    @PreAuthorize(WRITE)
    ResponseEntity<OrderV2Dto> submitToHub(@PathVariable String paymentId, @RequestHeader("Idempotency-Key") String key) {
        String tenant = Caller.current().tenantId();
        String correlation = Correlation.current();
        return outside(tenant, "submitOrderV2", key, "submit|" + paymentId,
                () -> OrderV2Dto.of(orders.submitToHub(tenant, paymentId, key, correlation)));
    }

    @PostMapping("/{paymentId}:query-hub-status")
    @PreAuthorize(WRITE)
    ResponseEntity<OrderV2Dto> queryHubStatus(@PathVariable String paymentId, @RequestHeader("Idempotency-Key") String key) {
        String tenant = Caller.current().tenantId();
        String correlation = Correlation.current();
        return outside(tenant, "queryOrderV2", key, "query|" + paymentId,
                () -> OrderV2Dto.of(orders.queryHubStatus(tenant, paymentId, correlation)));
    }

    @PostMapping("/{paymentId}:mark-status-unknown")
    @PreAuthorize(WRITE)
    ResponseEntity<OrderV2Dto> markStatusUnknown(@PathVariable String paymentId, @RequestHeader("Idempotency-Key") String key) {
        Caller caller = Caller.current();
        return answer(idempotent.execute(caller.tenantId(), "unknownOrderV2", key, "unknown|" + paymentId, 200, OrderV2Dto.class,
                () -> OrderV2Dto.of(orders.markStatusUnknown(caller.tenantId(), paymentId, Correlation.current()))));
    }

    @PostMapping("/{paymentId}:resolve")
    @PreAuthorize("hasAuthority('SCOPE_payments:repair')")
    ResponseEntity<OrderV2Dto> resolve(@PathVariable String paymentId, @RequestHeader("Idempotency-Key") String key,
                                       @RequestBody ResolveV2 b) {
        require(b != null && b.outcome() != null && b.evidenceRef() != null && b.repairItemId() != null && b.makerId() != null
                && b.checkerId() != null, "outcome");
        if (!"SETTLED".equals(b.outcome()) && !"FAILED".equals(b.outcome())) {
            throw ProblemException.validation("outcome", "must be SETTLED or FAILED");
        }
        Caller caller = Caller.current();
        var command = new OrderV2UseCase.Resolve("SETTLED".equals(b.outcome()), b.evidenceRef(), b.repairItemId(), b.makerId(),
                b.checkerId(), b.reasonCode());
        return answer(idempotent.execute(caller.tenantId(), "resolveOrderV2", key, "resolve|" + paymentId + "|" + json.writeValueAsString(b),
                200, OrderV2Dto.class, () -> OrderV2Dto.of(orders.resolve(caller.tenantId(), paymentId, command, Correlation.current()))));
    }

    private ResponseEntity<OrderV2Dto> step(String paymentId, String key, String text, Transition t) {
        Caller caller = Caller.current();
        return answer(idempotent.execute(caller.tenantId(), "transitionOrderV2:" + t.step(), key, paymentId + "|" + text, 200,
                OrderV2Dto.class, () -> OrderV2Dto.of(orders.transition(caller.tenantId(), paymentId, t, Correlation.current()))));
    }

    /** Idempotent on the key, with the effect's own transactions: the call to another system is never inside one. */
    private ResponseEntity<OrderV2Dto> outside(String tenant, String operation, String key, String text, Supplier<OrderV2Dto> effect) {
        Idempotency.Claim claim = idempotency.claim(tenant, operation, key, Idempotency.hash(text));
        if (claim.replay()) {
            return answer(new Result<>(200, json.readValue(claim.body(), OrderV2Dto.class), true));
        }
        OrderV2Dto body;
        try {
            body = effect.get();
        } catch (RuntimeException e) {
            idempotency.abandon(tenant, operation, key);
            throw e;
        }
        idempotency.complete(tenant, operation, key, 200, json.writeValueAsString(body));
        return answer(new Result<>(200, body, false));
    }

    private static void validate(CreateV2 b) {
        if (b == null || b.paymentId() == null || b.paymentType() == null || b.partyId() == null || b.debtorAccount() == null
                || b.debtorAccount().accountId() == null || b.amount() == null || b.amount().currency() == null
                || b.amount().amountMinor() == null || b.creditor() == null || b.uetr() == null || b.endToEndId() == null) {
            throw ProblemException.validation("body",
                    "paymentId, paymentType, partyId, debtorAccount, amount, creditor, uetr and endToEndId are required");
        }
        if (!PAYMENT_ID.matcher(b.paymentId()).matches()) {
            throw ProblemException.validation("paymentId", "must match ^pmt_[0-9A-Z]{26}$");
        }
        if (b.amount().amountMinor() <= 0) {
            throw ProblemException.validation("amount.amountMinor", "must be greater than zero");
        }
        if (b.endToEndId().isEmpty() || b.endToEndId().length() > 35) {
            throw ProblemException.validation("endToEndId", "must be 1 to 35 characters");
        }
        try {
            UUID.fromString(b.uetr());
        } catch (IllegalArgumentException e) {
            throw ProblemException.validation("uetr", "must be a UUID");
        }
        schedule(b.schedule()); // refuses a malformed schedule before anything is stored
    }

    /** The {@code schedule} object of the request as the use case reads it; null when the order is not scheduled. */
    @SuppressWarnings("unchecked")
    static OrderV2UseCase.Schedule schedule(Map<String, Object> raw) {
        if (raw == null || raw.isEmpty()) {
            return null;
        }
        Recurrence recurrence = null;
        if (raw.get("recurrence") != null) {
            if (!(raw.get("recurrence") instanceof Map<?, ?> r)) {
                throw ProblemException.validation("schedule.recurrence", "must be an object");
            }
            Map<String, Object> m = (Map<String, Object>) r;
            try {
                recurrence = new Recurrence(Recurrence.Frequency.valueOf(String.valueOf(m.get("frequency"))),
                        m.get("interval") == null ? 1 : ((Number) m.get("interval")).intValue(),
                        m.get("count") == null ? null : ((Number) m.get("count")).intValue(),
                        m.get("endDate") == null ? null : LocalDate.parse(m.get("endDate").toString()),
                        m.get("businessDayRule") == null ? null : BusinessCalendar.Rule.valueOf(m.get("businessDayRule").toString()));
            } catch (RuntimeException e) {
                throw ProblemException.validation("schedule.recurrence", "frequency, interval, count, endDate or businessDayRule is not valid");
            }
            if (recurrence.interval() > 12 || recurrence.count() != null && recurrence.count() > 999) {
                throw ProblemException.validation("schedule.recurrence", "interval is at most 12 and count at most 999");
            }
        }
        String id = raw.get("standingInstructionId") == null ? null : raw.get("standingInstructionId").toString();
        Integer occurrence = raw.get("occurrence") instanceof Number n ? n.intValue() : null;
        if (recurrence == null && id == null) {
            return null;
        }
        return new OrderV2UseCase.Schedule(recurrence, id, occurrence);
    }

    private static void require(boolean ok, String field) {
        if (!ok) {
            throw ProblemException.validation(field, "is required");
        }
    }

    private static ResponseEntity<OrderV2Dto> answer(Result<OrderV2Dto> result) {
        ResponseEntity.BodyBuilder builder = ResponseEntity.status(result.status());
        if (result.replay()) {
            builder.header("Idempotency-Replayed", "true");
        }
        return builder.body(result.body());
    }
}
