package com.horus.bap.payments.adapter.in.web;

import com.horus.bap.commons.web.Caller;
import com.horus.bap.commons.web.Correlation;
import com.horus.bap.commons.web.IdempotentExecutor;
import com.horus.bap.commons.web.IdempotentExecutor.Result;
import com.horus.bap.commons.web.ProblemException;
import com.horus.bap.payments.adapter.in.web.Dtos.BlockDto;
import com.horus.bap.payments.adapter.in.web.Dtos.BlockListDto;
import com.horus.bap.payments.adapter.in.web.Dtos.ControlAuditDto;
import com.horus.bap.payments.adapter.in.web.Dtos.ControlAuditListDto;
import com.horus.bap.payments.adapter.in.web.Dtos.ControlsDto;
import com.horus.bap.payments.adapter.in.web.Dtos.CreateBlockRequest;
import com.horus.bap.payments.adapter.in.web.Dtos.EvaluateControlRequest;
import com.horus.bap.payments.adapter.in.web.Dtos.LiftBlockRequest;
import com.horus.bap.payments.adapter.in.web.Dtos.UpdateKillSwitchRequest;
import com.horus.bap.payments.application.port.in.ControlUseCase;
import com.horus.bap.payments.application.port.in.ControlUseCase.ApproveBlock;
import com.horus.bap.payments.application.port.in.ControlUseCase.CreateBlock;
import com.horus.bap.payments.application.port.in.ControlUseCase.LiftBlock;
import com.horus.bap.payments.application.port.in.ControlUseCase.SetKillSwitch;
import com.horus.bap.payments.domain.model.ControlEvaluation;
import com.horus.bap.payments.domain.model.PaymentBlock;
import com.horus.bap.payments.domain.model.PaymentControl;
import java.time.Clock;
import java.time.Instant;
import org.springframework.http.ResponseEntity;
import org.springframework.security.access.prepost.PreAuthorize;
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

    private static final long DEFAULT_LAPSE_SECONDS = 86_400L;
    private static final long MAX_LAPSE_SECONDS = 2_592_000L;

    private final ControlUseCase controls;
    private final IdempotentExecutor idempotent;
    private final TransactionTemplate tx;
    private final Clock clock;

    ControlController(ControlUseCase controls, IdempotentExecutor idempotent, TransactionTemplate tx, Clock clock) {
        this.controls = controls;
        this.idempotent = idempotent;
        this.tx = tx;
        this.clock = clock;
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

    @PostMapping("/payment-blocks")
    @PreAuthorize("hasAnyAuthority('SCOPE_payments:operator', 'SCOPE_svc:payments.write') and @operatorSession.allows(authentication)")
    ResponseEntity<BlockDto> createBlock(
        @RequestHeader("Idempotency-Key") String key,
        @RequestBody CreateBlockRequest body
    ) {
        if (body == null || body.reason() == null || body.reason().isBlank()) {
            throw ProblemException.validation("reason", "reason is required");
        }
        Instant expiresAt = resolveExpiresAt(body);
        Caller caller = Caller.current();
        String actor = actorOf(caller);
        String payloadKey = String.join("|", "createBlock", String.valueOf(body.partyId()),
            String.valueOf(body.paymentType()), body.reason().trim(), expiresAt.toString());
        Result<BlockDto> res = idempotent.execute(caller.tenantId(), "createBlock", key, payloadKey, 201, BlockDto.class,
            () -> dto(controls.createBlock(new CreateBlock(
                caller.tenantId(), body.partyId(), body.paymentType(), body.reason(), expiresAt, actor, Correlation.current()))));
        return answer(res);
    }

    @GetMapping("/payment-blocks")
    @PreAuthorize("hasAnyAuthority('SCOPE_payments:operator', 'SCOPE_svc:payments.read') and @operatorSession.allows(authentication)")
    BlockListDto listBlocks(@RequestParam(required = false) String partyId) {
        String tenantId = Caller.current().tenantId();
        var list = tx.execute(status -> controls.listBlocks(tenantId, partyId));
        return new BlockListDto(list.stream().map(this::dto).toList());
    }

    @GetMapping("/payment-blocks/{blockId}")
    @PreAuthorize("hasAnyAuthority('SCOPE_payments:operator', 'SCOPE_svc:payments.read') and @operatorSession.allows(authentication)")
    ResponseEntity<BlockDto> getBlock(@PathVariable String blockId) {
        String tenantId = Caller.current().tenantId();
        BlockDto dto = dto(tx.execute(status -> controls.getBlock(tenantId, blockId)));
        return ResponseEntity.ok().eTag(etag(dto.version())).body(dto);
    }

    @PostMapping("/payment-blocks/{blockId}:approve")
    @PreAuthorize("hasAnyAuthority('SCOPE_payments:operator', 'SCOPE_svc:payments.write') and @operatorSession.allows(authentication)")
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
                new ApproveBlock(caller.tenantId(), blockId, expectedVersion, actor, Correlation.current()))));
        return answer(res);
    }

    @PostMapping("/payment-blocks/{blockId}:lift")
    @PreAuthorize("hasAnyAuthority('SCOPE_payments:operator', 'SCOPE_svc:payments.write') and @operatorSession.allows(authentication)")
    ResponseEntity<BlockDto> liftBlock(
        @PathVariable String blockId,
        @RequestHeader("Idempotency-Key") String key,
        @RequestHeader(value = "If-Match", required = false) String ifMatch,
        @RequestBody(required = false) LiftBlockRequest body
    ) {
        long expectedVersion = parseIfMatch(ifMatch);
        Caller caller = Caller.current();
        String actor = actorOf(caller);
        String reason = body == null ? null : body.reason();
        Result<BlockDto> res = idempotent.execute(caller.tenantId(), "liftBlock", key,
            "lift|" + blockId + "|" + expectedVersion + "|" + String.valueOf(reason), 200, BlockDto.class,
            () -> dto(controls.liftBlock(
                new LiftBlock(caller.tenantId(), blockId, expectedVersion, reason, actor, Correlation.current()))));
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

    private Instant resolveExpiresAt(CreateBlockRequest body) {
        if (body.expiresAt() != null) {
            return body.expiresAt();
        }
        long seconds = body.lapseAfterSeconds() != null ? body.lapseAfterSeconds() : DEFAULT_LAPSE_SECONDS;
        if (seconds <= 0 || seconds > MAX_LAPSE_SECONDS) {
            throw ProblemException.validation("lapseAfterSeconds", "must be between 1 and " + MAX_LAPSE_SECONDS);
        }
        return clock.instant().plusSeconds(seconds);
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
