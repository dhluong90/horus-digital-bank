package com.horus.bap.payments.adapter.in.web;

import com.horus.bap.commons.web.Caller;
import com.horus.bap.commons.web.Correlation;
import com.horus.bap.commons.web.IdempotentExecutor;
import com.horus.bap.commons.web.IdempotentExecutor.Result;
import com.horus.bap.commons.web.ProblemException;
import com.horus.bap.payments.adapter.in.web.Dtos.BlockCustomerDto;
import com.horus.bap.payments.adapter.in.web.Dtos.BlockCustomerRequest;
import com.horus.bap.payments.adapter.in.web.Dtos.BlockDto;
import com.horus.bap.payments.adapter.in.web.Dtos.BlockListDto;
import com.horus.bap.payments.adapter.in.web.Dtos.ControlAuditDto;
import com.horus.bap.payments.adapter.in.web.Dtos.ControlAuditListDto;
import com.horus.bap.payments.adapter.in.web.Dtos.ControlsDto;
import com.horus.bap.payments.adapter.in.web.Dtos.CreateBlockRequest;
import com.horus.bap.payments.adapter.in.web.Dtos.EvaluateControlRequest;
import com.horus.bap.payments.adapter.in.web.Dtos.LiftBlockRequest;
import com.horus.bap.payments.adapter.in.web.Dtos.UpdateKillSwitchRequest;
import com.horus.bap.payments.application.port.in.BlockCustomerUseCase;
import com.horus.bap.payments.application.port.in.ControlUseCase;
import com.horus.bap.payments.application.port.in.ControlUseCase.ApproveBlock;
import com.horus.bap.payments.application.port.in.ControlUseCase.CreateBlock;
import com.horus.bap.payments.application.port.in.ControlUseCase.LiftBlock;
import com.horus.bap.payments.application.port.in.ControlUseCase.SetKillSwitch;
import com.horus.bap.payments.config.M4Properties;
import com.horus.bap.payments.domain.model.BlockStatus;
import com.horus.bap.payments.domain.model.ControlEvaluation;
import com.horus.bap.payments.domain.model.CustomerLookup;
import com.horus.bap.payments.domain.model.PaymentBlock;
import com.horus.bap.payments.domain.model.PaymentControl;
import java.time.Instant;
import java.util.Map;
import java.util.Set;
import java.util.regex.Pattern;
import org.springframework.http.ResponseEntity;
import org.springframework.security.access.prepost.PreAuthorize;
import org.springframework.security.core.context.SecurityContextHolder;
import org.springframework.security.oauth2.server.resource.authentication.JwtAuthenticationToken;
import org.springframework.transaction.support.TransactionTemplate;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.PutMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestHeader;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;

/** Kill switch, operator block, and audit API (W19). */
@RestController
@RequestMapping("/api/v1")
class ControlController {

    /** The limits of the contract: {@code reason} of a block and of a lift, and {@code CustomerNumber}. */
    private static final int MAX_REASON = 200;
    private static final Pattern CUSTOMER_NUMBER = Pattern.compile("[A-Za-z0-9][A-Za-z0-9_-]{0,63}");
    private static final String NO_CUSTOMER = "No customer has this number. Check it again.";

    // The scope opens the area; the realm role says who may do what, and a viewer's token is refused whatever scopes it holds (D-150).
    private static final String BLOCK_MAKER = "hasAuthority('SCOPE_payments:operator') and @opsAccess.maker(authentication)";
    private static final String BLOCK_CHECKER =
        "hasAnyAuthority('SCOPE_payments:operator', 'SCOPE_svc:payments.write') and @opsAccess.checker(authentication)";

    private final ControlUseCase controls;
    private final BlockCustomerUseCase blockCustomers;
    private final IdempotentExecutor idempotent;
    private final TransactionTemplate tx;
    private final M4Properties.Recall recall;

    ControlController(ControlUseCase controls, BlockCustomerUseCase blockCustomers, IdempotentExecutor idempotent, TransactionTemplate tx,
                      M4Properties.Recall recall) {
        this.controls = controls;
        this.blockCustomers = blockCustomers;
        this.idempotent = idempotent;
        this.tx = tx;
        this.recall = recall;
    }

    @GetMapping("/payment-controls/{partyId}")
    @PreAuthorize("hasAnyAuthority('SCOPE_svc:payments.read', 'SCOPE_payments:read')")
    ResponseEntity<ControlsDto> getControls(
        @PathVariable String partyId,
        @RequestParam(required = false) String paymentType
    ) {
        String tenantId = Caller.current().tenantId();
        ControlEvaluation eval = tx.execute(status -> controls.evaluate(tenantId, partyId, paymentType, Correlation.current()));
        return ResponseEntity.ok().eTag(etag(eval.version())).body(ControlsDto.of(eval, controls::namesOf));
    }

    @PutMapping("/payment-controls/{partyId}")
    @PreAuthorize("hasAnyAuthority('SCOPE_svc:payments.write', 'SCOPE_payment-controls:write')")
    ResponseEntity<ControlsDto> updateControls(
        @PathVariable String partyId,
        @RequestHeader(value = "If-Match", required = false) String ifMatch,
        @RequestBody UpdateKillSwitchRequest body
    ) {
        long expectedVersion = parseIfMatch(ifMatch);
        if (body == null || body.killSwitch() == null) {
            throw ProblemException.validation("killSwitch", "killSwitch is required");
        }
        Caller caller = Caller.current();
        String corr = Correlation.current();
        ControlsDto dto = tx.execute(status -> {
            PaymentControl updated = controls.setKillSwitch(new SetKillSwitch(
                caller.tenantId(), partyId, expectedVersion, body.killSwitch(), body.reason(), actorOf(caller), corr));
            ControlEvaluation eval = controls.evaluate(caller.tenantId(), partyId, null, corr);
            return ControlsDto.fromControl(updated, eval, controls::namesOf);
        });
        return ResponseEntity.ok().eTag(etag(dto.version())).body(dto);
    }

    @PostMapping("/payment-controls/{partyId}:evaluate")
    @PreAuthorize("hasAnyAuthority('SCOPE_svc:payments.read', 'SCOPE_payments:read', 'SCOPE_svc:payments.write')")
    ResponseEntity<ControlsDto> evaluate(
        @PathVariable String partyId,
        @RequestBody(required = false) EvaluateControlRequest body
    ) {
        String tenantId = Caller.current().tenantId();
        String paymentType = body == null ? null : body.paymentType();
        ControlEvaluation eval = tx.execute(status -> controls.evaluate(tenantId, partyId, paymentType, Correlation.current()));
        if (!eval.allowed()) {
            String title = "DIGITAL_PAYMENTS_FROZEN".equals(eval.reasonCode())
                ? "Digital payments frozen"
                : "Payment blocked";
            throw ProblemException.unprocessable(eval.reasonCode(), title, eval.reasonMessage());
        }
        return ResponseEntity.ok().eTag(etag(eval.version())).body(ControlsDto.of(eval, controls::namesOf));
    }

    /** Whose number is this? The name comes back masked and the lookup is audited (#666, D-151). */
    @GetMapping("/payment-blocks/customers/{partyId}")
    @PreAuthorize(BLOCK_MAKER)
    BlockCustomerDto findBlockCustomer(@PathVariable String partyId) {
        requireCustomerNumber(partyId);
        Caller caller = Caller.current();
        CustomerLookup found = blockCustomers.lookUp(caller.tenantId(), partyId, actorOf(caller));
        return switch (found.outcome()) {
            case FOUND -> new BlockCustomerDto(partyId, found.nameMasked());
            case NOT_FOUND -> throw ProblemException.notFound("CUSTOMER_NOT_FOUND", NO_CUSTOMER);
            case UNAVAILABLE -> throw ProblemException.unavailable("CUSTOMER_UNAVAILABLE", "The customer's name could not be checked.");
        };
    }

    /**
     * Blocks the one customer the path names, so a block of every customer cannot start here (#666, D-151). An unknown number is refused.
     * When the customer service does not answer, the block still starts, without a name: an outage must not stop an urgent block.
     */
    @PostMapping("/payment-blocks/customers/{partyId}:block")
    @PreAuthorize(BLOCK_MAKER)
    ResponseEntity<BlockDto> blockCustomer(
        @PathVariable String partyId,
        @RequestHeader("Idempotency-Key") String key,
        @RequestBody BlockCustomerRequest body
    ) {
        requireCustomerNumber(partyId);
        String reason = requireReason(body == null ? null : body.reason());
        refuseUnknown(body.unknown());
        controls.requireLapse(body.lapseAfterSeconds());
        Caller caller = Caller.current();
        String actor = actorOf(caller);
        // Read before the transaction, judged inside it: no HTTP while a connection is held, and a replay gives the first answer.
        CustomerLookup customer = blockCustomers.lookUp(caller.tenantId(), partyId, actor);
        Result<BlockDto> res = idempotent.execute(caller.tenantId(), "blockCustomer", key,
            blockRequest("blockCustomer", partyId, body.paymentType(), body.lapseAfterSeconds(), null, reason), 201, BlockDto.class,
            () -> {
                if (customer.outcome() == CustomerLookup.Outcome.NOT_FOUND) {
                    throw ProblemException.unprocessable("CUSTOMER_NOT_FOUND", "Unknown customer", NO_CUSTOMER);
                }
                return dto(controls.blockCustomer(new CreateBlock(caller.tenantId(), partyId, body.paymentType(), reason,
                    null, actor, Correlation.current(), operatorName(), customer.nameMasked(), body.lapseAfterSeconds())));
            });
        return answer(res);
    }

    @PostMapping("/payment-blocks")
    @PreAuthorize("hasAnyAuthority('SCOPE_payments:operator', 'SCOPE_svc:payments.write') and @opsAccess.makerOrChecker(authentication)")
    ResponseEntity<BlockDto> createBlock(
        @RequestHeader("Idempotency-Key") String key,
        @RequestBody CreateBlockRequest body
    ) {
        String reason = requireReason(body == null ? null : body.reason());
        refuseUnknown(body.unknown());
        requireCustomerNumber(body.partyId());
        Caller caller = Caller.current();
        String actor = actorOf(caller);
        String request = blockRequest("createBlock", body.partyId(), body.paymentType(), body.lapseAfterSeconds(), body.expiresAt(), reason);
        Result<BlockDto> res = idempotent.execute(caller.tenantId(), "createBlock", key, request, 201, BlockDto.class,
            () -> dto(controls.createBlock(new CreateBlock(caller.tenantId(), body.partyId(), body.paymentType(), reason,
                body.expiresAt(), actor, Correlation.current(), operatorName(), null,
                body.lapseAfterSeconds()))));
        return answer(res);
    }

    @GetMapping("/payment-blocks")
    @PreAuthorize("hasAnyAuthority('SCOPE_payments:operator', 'SCOPE_svc:payments.read') and @opsAccess.makerOrChecker(authentication)")
    BlockListDto listBlocks(@RequestParam(required = false) String partyId, @RequestParam(required = false) Set<BlockStatus> status) {
        String tenantId = Caller.current().tenantId();
        var list = tx.execute(s -> controls.listBlocks(tenantId, partyId));
        return new BlockListDto(list.stream().filter(b -> status == null || status.isEmpty() || status.contains(b.status()))
            .map(this::dto).toList());
    }

    @GetMapping("/payment-blocks/{blockId}")
    @PreAuthorize("hasAnyAuthority('SCOPE_payments:operator', 'SCOPE_svc:payments.read') and @opsAccess.makerOrChecker(authentication)")
    ResponseEntity<BlockDto> getBlock(@PathVariable String blockId) {
        String tenantId = Caller.current().tenantId();
        BlockDto dto = dto(tx.execute(status -> controls.getBlock(tenantId, blockId)));
        return ResponseEntity.ok().eTag(etag(dto.version())).body(dto);
    }

    @PostMapping("/payment-blocks/{blockId}:approve")
    @PreAuthorize(BLOCK_CHECKER)
    ResponseEntity<BlockDto> approveBlock(
        @PathVariable String blockId,
        @RequestHeader("Idempotency-Key") String key,
        @RequestHeader(value = "If-Match", required = false) String ifMatch
    ) {
        long expectedVersion = parseIfMatch(ifMatch);
        Caller caller = Caller.current();
        String actor = actorOf(caller);
        Result<BlockDto> res = idempotent.execute(caller.tenantId(), "approveBlock", key,
            "approve|" + blockId + "|" + expectedVersion, 200, BlockDto.class,
            () -> dto(controls.approveBlock(
                new ApproveBlock(caller.tenantId(), blockId, expectedVersion, actor, Correlation.current(), operatorName(),
                    LinkedCustomers.of(recall)))));
        return answer(res);
    }

    /** One step, by a checker, with a reason (D-151). The body stays optional in the contract; a lift without a reason is a 422. */
    @PostMapping("/payment-blocks/{blockId}:lift")
    @PreAuthorize(BLOCK_CHECKER)
    ResponseEntity<BlockDto> liftBlock(
        @PathVariable String blockId,
        @RequestHeader("Idempotency-Key") String key,
        @RequestHeader(value = "If-Match", required = false) String ifMatch,
        @RequestBody(required = false) LiftBlockRequest body
    ) {
        long expectedVersion = parseIfMatch(ifMatch);
        String reason = requireReason(body == null ? null : body.reason());
        Caller caller = Caller.current();
        String actor = actorOf(caller);
        Result<BlockDto> res = idempotent.execute(caller.tenantId(), "liftBlock", key,
            "lift|" + blockId + "|" + expectedVersion + "|" + reason, 200, BlockDto.class,
            () -> dto(controls.liftBlock(
                new LiftBlock(caller.tenantId(), blockId, expectedVersion, reason, actor, Correlation.current(), operatorName(),
                    LinkedCustomers.of(recall)))));
        return answer(res);
    }

    @GetMapping("/payment-control-audits")
    @PreAuthorize("hasAnyAuthority('SCOPE_payments:operator', 'SCOPE_svc:payments.read') and @operatorSession.allows(authentication)")
    ControlAuditListDto listAudit(
        @RequestParam(required = false) String partyId,
        @RequestParam(defaultValue = "50") int limit
    ) {
        if (limit < 1 || limit > 100) {
            throw ProblemException.validation("limit", "limit must be between 1 and 100");
        }
        String tenantId = Caller.current().tenantId();
        return new ControlAuditListDto(
            controls.listAudit(tenantId, partyId, limit).stream().map(ControlAuditDto::of).toList());
    }

    /** What the client sent and nothing else: a lapse time worked out from the clock would make every repeat a different request. */
    private static String blockRequest(String operation, String partyId, String paymentType, Long lapseAfterSeconds, Instant expiresAt,
                                       String reason) {
        return String.join("|", operation, String.valueOf(partyId), String.valueOf(paymentType), String.valueOf(lapseAfterSeconds),
            String.valueOf(expiresAt), reason);
    }

    private static String requireReason(String reason) {
        if (reason == null || reason.isBlank()) {
            throw ProblemException.validation("reason", "reason is required");
        }
        String clean = reason.strip();
        if (clean.length() > MAX_REASON) {
            throw ProblemException.validation("reason", "reason must be at most " + MAX_REASON + " characters");
        }
        return clean;
    }

    /** A misspelled field would otherwise be dropped, and the block would not be the one that was meant. */
    private static void refuseUnknown(Map<String, Object> unknown) {
        if (unknown != null && !unknown.isEmpty()) {
            throw ProblemException.validation("body", "has a field this request does not take");
        }
    }

    private static void requireCustomerNumber(String partyId) {
        if (partyId == null || !CUSTOMER_NUMBER.matcher(partyId).matches()) {
            throw ProblemException.validation("partyId", "is not a customer number");
        }
    }

    private static long parseIfMatch(String header) {
        if (header == null || header.isBlank()) {
            throw new ProblemException(428, "PRECONDITION_REQUIRED", "Precondition required",
                "If-Match header carrying the current resource ETag version is required.");
        }
        String normalized = header.trim();
        if (normalized.startsWith("W/")) {
            normalized = normalized.substring(2).trim();
        }
        if (normalized.startsWith("\"") && normalized.endsWith("\"") && normalized.length() >= 2) {
            normalized = normalized.substring(1, normalized.length() - 1);
        }
        try {
            return Long.parseLong(normalized);
        } catch (NumberFormatException e) {
            throw ProblemException.validation("If-Match", "must carry an integer version ETag");
        }
    }

    private static String etag(long version) {
        return "\"" + version + "\"";
    }

    /** The operator as the sign-in names them, for other operators to read; null when the token has no name. */
    private static String operatorName() {
        if (!(SecurityContextHolder.getContext().getAuthentication() instanceof JwtAuthenticationToken t)) {
            return null;
        }
        String name = t.getToken().getClaimAsString("name");
        return name != null && !name.isBlank() ? name.strip() : t.getToken().getClaimAsString("preferred_username");
    }

    private static String actorOf(Caller caller) {
        return caller.subject() != null && !caller.subject().isBlank() ? caller.subject() : "operator";
    }

    private BlockDto dto(PaymentBlock block) {
        return BlockDto.of(block, controls::namesOf);
    }

    private static ResponseEntity<BlockDto> answer(Result<BlockDto> result) {
        ResponseEntity.BodyBuilder builder = ResponseEntity.status(result.status())
            .eTag(etag(result.body().version()));
        if (result.replay()) {
            builder.header("Idempotency-Replayed", "true");
        }
        return builder.body(result.body());
    }
}
