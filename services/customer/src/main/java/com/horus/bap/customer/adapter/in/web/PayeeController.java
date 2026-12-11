package com.horus.bap.customer.adapter.in.web;

import com.horus.bap.commons.web.Caller;
import com.horus.bap.commons.web.Correlation;
import com.horus.bap.commons.web.IdempotentExecutor;
import com.horus.bap.commons.web.ProblemException;
import com.horus.bap.customer.adapter.in.web.Dtos.AddPayeeRequest;
import com.horus.bap.customer.adapter.in.web.Dtos.PayeeDto;
import com.horus.bap.customer.adapter.in.web.Dtos.RenamePayeeRequest;
import com.horus.bap.customer.application.port.in.PayeeUseCase;
import com.horus.bap.customer.application.port.in.PayeeUseCase.Add;
import com.horus.bap.customer.application.port.in.PayeeUseCase.Spent;
import com.horus.bap.customer.application.port.out.PayeeStepUp;
import com.horus.bap.customer.application.service.PayeeBindings;
import java.util.Map;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.http.ResponseEntity;
import org.springframework.security.access.prepost.PreAuthorize;
import org.springframework.web.bind.annotation.DeleteMapping;
import org.springframework.web.bind.annotation.PatchMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestHeader;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

/**
 * Add, rename and delete a customer's payees (#294). The customer is the on-behalf customer of the caller and the path must
 * name the same party. Each change spends a one-time iam step-up first, outside any transaction, with the binding rebuilt here
 * (ADR-0010); the effect and its stored answer then commit once per Idempotency-Key.
 */
@RestController
@RequestMapping("/api/v1/parties/{partyId}/payees")
class PayeeController {

    private static final Logger LOG = LoggerFactory.getLogger(PayeeController.class);
    static final String STEP_UP_HEADER = "X-Step-Up-Token";

    private final PayeeUseCase payees;
    private final PayeeStepUp stepUp;
    private final IdempotentExecutor idempotent;

    PayeeController(PayeeUseCase payees, PayeeStepUp stepUp, IdempotentExecutor idempotent) {
        this.payees = payees;
        this.stepUp = stepUp;
        this.idempotent = idempotent;
    }

    @PostMapping
    @PreAuthorize("hasAuthority('SCOPE_svc:customer.write')")
    ResponseEntity<PayeeDto> add(@PathVariable String partyId, @RequestHeader("Idempotency-Key") String key,
                                 @RequestHeader(value = STEP_UP_HEADER, required = false) String token, @RequestBody AddPayeeRequest body) {
        Caller caller = actingFor(partyId);
        if (body == null) {
            throw ProblemException.validation("body", "is required");
        }
        Add cmd = new Add(caller.tenantId(), partyId, body.name(), body.accountId(), body.bankCode(), body.proxyType(), body.proxyValue(),
                Correlation.current());
        payees.validate(cmd);
        Spent spent = spend(caller, "payee-add", key, token, PayeeBindings.ADD, PayeeBindings.forAdd(cmd));
        String fingerprint = "add|" + partyId + "|" + cmd.name() + "|" + cmd.accountId() + "|" + cmd.bankCode() + "|" + cmd.proxyType()
                + "|" + cmd.proxyValue();
        return answer(idempotent.execute(caller.tenantId(), "addPayee", key, fingerprint, 201, PayeeDto.class,
                () -> PayeeDto.of(payees.add(cmd, spent))));
    }

    @PatchMapping("/{payeeId}")
    @PreAuthorize("hasAuthority('SCOPE_svc:customer.write')")
    ResponseEntity<PayeeDto> rename(@PathVariable String partyId, @PathVariable String payeeId, @RequestHeader("Idempotency-Key") String key,
                                    @RequestHeader(value = STEP_UP_HEADER, required = false) String token,
                                    @RequestBody RenamePayeeRequest body) {
        Caller caller = actingFor(partyId);
        if (body == null) {
            throw ProblemException.validation("body", "is required");
        }
        payees.validateRename(body.name());
        Spent spent = spend(caller, "payee-rename", key, token, PayeeBindings.RENAME, PayeeBindings.forRename(payeeId, body.name()));
        String fingerprint = "rename|" + partyId + "|" + payeeId + "|" + body.name().strip();
        return answer(idempotent.execute(caller.tenantId(), "renamePayee", key, fingerprint, 200, PayeeDto.class,
                () -> PayeeDto.of(payees.rename(caller.tenantId(), partyId, payeeId, body.name(), spent, Correlation.current()))));
    }

    @DeleteMapping("/{payeeId}")
    @PreAuthorize("hasAuthority('SCOPE_svc:customer.write')")
    ResponseEntity<PayeeDto> delete(@PathVariable String partyId, @PathVariable String payeeId, @RequestHeader("Idempotency-Key") String key,
                                    @RequestHeader(value = STEP_UP_HEADER, required = false) String token) {
        Caller caller = actingFor(partyId);
        Spent spent = spend(caller, "payee-delete", key, token, PayeeBindings.DELETE, PayeeBindings.forDelete(payeeId));
        return answer(idempotent.execute(caller.tenantId(), "deletePayee", key, "delete|" + partyId + "|" + payeeId, 200, PayeeDto.class,
                () -> PayeeDto.of(payees.delete(caller.tenantId(), partyId, payeeId, spent, Correlation.current()))));
    }

    /** payments records that a payment to this payee was signed with step-up; no step-up is spent here, payments spent it. */
    @PostMapping("/{payeeId}/first-payment")
    @PreAuthorize("hasAuthority('SCOPE_svc:customer.write')")
    ResponseEntity<PayeeDto> firstPayment(@PathVariable String partyId, @PathVariable String payeeId,
                                          @RequestHeader("Idempotency-Key") String key) {
        Caller caller = actingFor(partyId);
        return answer(idempotent.execute(caller.tenantId(), "payeeFirstPayment", key, "first|" + partyId + "|" + payeeId, 200, PayeeDto.class,
                () -> PayeeDto.of(payees.recordFirstPayment(caller.tenantId(), partyId, payeeId, Correlation.current()))));
    }

    /** The path names the customer the calling service acts for, and nobody else. */
    private static Caller actingFor(String partyId) {
        Caller caller = Caller.current();
        if (!caller.requireCustomer().equals(partyId)) {
            throw new ProblemException(403, "CUSTOMER_MISMATCH", "Forbidden", "partyId is not the customer the calling service acts for.");
        }
        return caller;
    }

    private Spent spend(Caller caller, String operation, String key, String token, String action, Map<String, String> binding) {
        if (token == null || token.isBlank()) {
            throw ProblemException.unprocessable("STEP_UP_REQUIRED", "Step-up required", "Confirm it's you first, then repeat the call with the step-up token.");
        }
        PayeeStepUp.Outcome outcome;
        try {
            outcome = stepUp.consume(caller.tenantId(), caller.customerId(), caller.tenantId() + ":" + operation + ":" + key, token, action, binding);
        } catch (PayeeStepUp.Unavailable e) {
            LOG.warn("{} not done: iam step-up unavailable ({})", operation, e.getMessage());
            throw ProblemException.unavailable("STEP_UP_UNAVAILABLE",
                    "The step-up could not be checked; nothing was changed. Repeat the call with the same key.");
        }
        return switch (outcome) {
            case PayeeStepUp.Consumed c -> new Spent(c.authorisationRef(), c.authMethod(), c.verifiedAt());
            case PayeeStepUp.Refused r -> {
                LOG.info("{} refused: iam did not accept the step-up ({})", operation, r.code());
                throw ProblemException.unprocessable("STEP_UP_INVALID", "Step-up not accepted",
                        "The step-up does not approve this change. Ask the customer to confirm again.");
            }
        };
    }

    private static ResponseEntity<PayeeDto> answer(IdempotentExecutor.Result<PayeeDto> res) {
        ResponseEntity.BodyBuilder builder = ResponseEntity.status(res.status());
        if (res.replay()) {
            builder.header("Idempotency-Replayed", "true");
        }
        return builder.body(res.body());
    }
}
