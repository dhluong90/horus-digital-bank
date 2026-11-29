package com.horus.bap.payments.adapter.in.web;

import com.horus.bap.commons.money.Money;
import com.horus.bap.commons.web.Caller;
import com.horus.bap.commons.web.Correlation;
import com.horus.bap.commons.web.IdempotentExecutor;
import com.horus.bap.commons.web.IdempotentExecutor.Result;
import com.horus.bap.commons.web.ProblemException;
import com.horus.bap.payments.adapter.in.web.Dtos.AuthoriseOrder;
import com.horus.bap.payments.adapter.in.web.Dtos.CompleteOrder;
import com.horus.bap.payments.adapter.in.web.Dtos.OrderDto;
import com.horus.bap.payments.adapter.in.web.Dtos.OrderRequest;
import com.horus.bap.payments.adapter.in.web.Dtos.RejectOrder;
import com.horus.bap.payments.application.port.in.OrderUseCase;
import java.util.Set;
import org.springframework.http.ResponseEntity;
import org.springframework.security.access.prepost.PreAuthorize;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestHeader;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

/** Order lifecycle. Called by payment-process with a service token; every POST is idempotent on its key. */
@RestController
@RequestMapping("/api/v1/payment-orders")
class OrderController {

    private static final Set<String> SUPPORTED_TYPES = Set.of(
            "INTERNAL_TRANSFER", "OWN_TRANSFER", "SG_INTERNAL_OWN", "SG_INTERNAL_THIRD_PARTY",
            "SG_P2P", "SG_FAST", "SG_BILL", "BILL_PAYMENT");

    private final OrderUseCase orders;
    private final IdempotentExecutor idempotent;

    OrderController(OrderUseCase orders, IdempotentExecutor idempotent) {
        this.orders = orders;
        this.idempotent = idempotent;
    }

    @PostMapping
    @PreAuthorize("hasAuthority('SCOPE_svc:payments.write')")
    ResponseEntity<OrderDto> create(@RequestHeader("Idempotency-Key") String key, @RequestBody OrderRequest b) {
        if (b == null || b.paymentId() == null || b.paymentType() == null || b.partyId() == null || b.debtorAccountId() == null
                || b.creditorAccountId() == null || b.instructedAmount() == null || b.uetr() == null) {
            throw ProblemException.validation("body", "paymentId, paymentType, partyId, debtorAccountId, creditorAccountId, instructedAmount and uetr are required");
        }
        if (!SUPPORTED_TYPES.contains(b.paymentType())) {
            throw ProblemException.validation("paymentType", "unsupported paymentType: " + b.paymentType());
        }
        if (b.instructedAmount().amountMinor() <= 0) {
            throw ProblemException.validation("instructedAmount.amountMinor", "must be greater than zero");
        }
        Caller caller = Caller.current();
        String text = String.join("|", "create", b.paymentId(), b.paymentType(), b.partyId(), b.debtorAccountId(), b.creditorAccountId(),
                b.instructedAmount().currency(), String.valueOf(b.instructedAmount().amountMinor()), String.valueOf(b.remittanceInformation()),
                String.valueOf(b.endToEndId()), b.uetr());
        return answer(idempotent.execute(caller.tenantId(), "createOrder", key, text, 201, OrderDto.class, () -> OrderDto.of(
                orders.create(new OrderUseCase.Create(caller.tenantId(), b.paymentId(), b.paymentType(), b.partyId(), b.debtorAccountId(),
                        b.creditorAccountId(), Money.ofMinor(b.instructedAmount().currency(), b.instructedAmount().amountMinor()),
                        b.remittanceInformation(), b.endToEndId(), b.uetr(), Correlation.current())))));
    }

    @GetMapping("/{paymentId}")
    @PreAuthorize("hasAuthority('SCOPE_svc:payments.read')")
    OrderDto get(@PathVariable String paymentId) {
        return OrderDto.of(orders.get(Caller.current().tenantId(), paymentId));
    }

    @PostMapping("/{paymentId}:complete")
    @PreAuthorize("hasAuthority('SCOPE_svc:payments.write')")
    ResponseEntity<OrderDto> complete(@PathVariable String paymentId, @RequestHeader("Idempotency-Key") String key,
                                      @RequestBody CompleteOrder b) {
        if (b == null || b.holdId() == null || b.journalId() == null) {
            throw ProblemException.validation("body", "holdId and journalId are required");
        }
        Caller caller = Caller.current();
        return answer(idempotent.execute(caller.tenantId(), "completeOrder", key, "complete|" + paymentId + "|" + b.holdId() + "|" + b.journalId(),
                200, OrderDto.class, () -> OrderDto.of(orders.complete(caller.tenantId(), paymentId, b.holdId(), b.journalId(),
                        Correlation.current()))));
    }

    @PostMapping("/{paymentId}:reject")
    @PreAuthorize("hasAuthority('SCOPE_svc:payments.write')")
    ResponseEntity<OrderDto> reject(@PathVariable String paymentId, @RequestHeader("Idempotency-Key") String key,
                                    @RequestBody RejectOrder b) {
        if (b == null || b.reasonCode() == null || b.reasonMessage() == null) {
            throw ProblemException.validation("body", "reasonCode and reasonMessage are required");
        }
        Caller caller = Caller.current();
        return answer(idempotent.execute(caller.tenantId(), "rejectOrder", key, "reject|" + paymentId + "|" + b.reasonCode() + "|" + b.reasonMessage(),
                200, OrderDto.class, () -> OrderDto.of(orders.reject(caller.tenantId(), paymentId, b.reasonCode(), b.reasonMessage(),
                        Correlation.current()))));
    }

    @PostMapping("/{paymentId}:request-authorisation")
    @PreAuthorize("hasAuthority('SCOPE_svc:payments.write')")
    ResponseEntity<OrderDto> requestAuthorisation(@PathVariable String paymentId, @RequestHeader("Idempotency-Key") String key) {
        Caller caller = Caller.current();
        return answer(idempotent.execute(caller.tenantId(), "requestAuthorisation", key, "requestAuth|" + paymentId,
                200, OrderDto.class, () -> OrderDto.of(orders.requestAuthorisation(caller.tenantId(), paymentId, Correlation.current()))));
    }

    @PostMapping("/{paymentId}:authorise")
    @PreAuthorize("hasAnyAuthority('SCOPE_svc:payments.write', 'SCOPE_payments:write')")
    ResponseEntity<OrderDto> authorise(@PathVariable String paymentId, @RequestHeader("Idempotency-Key") String key,
                                       @RequestBody(required = false) AuthoriseOrder b) {
        Caller caller = Caller.current();
        String ref = b == null ? null : b.authorisationRef();
        String method = b == null ? null : b.authMethod();
        String fingerprint = "authorise|" + paymentId + "|" + String.valueOf(ref) + "|" + String.valueOf(method);
        return answer(idempotent.execute(caller.tenantId(), "authoriseOrder", key, fingerprint,
                200, OrderDto.class, () -> OrderDto.of(orders.authorise(caller.tenantId(), paymentId, ref, method, Correlation.current()))));
    }

    private static <T> ResponseEntity<T> answer(Result<T> result) {
        ResponseEntity.BodyBuilder builder = ResponseEntity.status(result.status());
        if (result.replay()) {
            builder.header("Idempotency-Replayed", "true");
        }
        return builder.body(result.body());
    }
}
