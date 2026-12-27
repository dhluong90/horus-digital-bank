package com.horus.bap.payments.adapter.in.web;

import com.horus.bap.commons.web.ProblemAdvice;
import com.horus.bap.commons.web.ProblemBody;
import com.horus.bap.commons.web.ProblemException;
import com.horus.bap.payments.application.service.BillerNotFound;
import com.horus.bap.payments.application.service.BlockAlreadyInForce;
import com.horus.bap.payments.application.service.BlockNotFound;
import com.horus.bap.payments.application.service.BlockStateConflict;
import com.horus.bap.payments.application.service.ControlVersionConflict;
import com.horus.bap.payments.application.port.out.CoreAccounts.CoreUnavailable;
import com.horus.bap.payments.application.service.AccountNotFound;
import com.horus.bap.payments.application.service.FastParticipantNotFound;
import com.horus.bap.payments.application.service.FourEyesViolation;
import com.horus.bap.payments.application.service.LimitExceeded;
import com.horus.bap.payments.application.service.LimitReservationNotFound;
import com.horus.bap.payments.application.service.OrderNotFound;
import com.horus.bap.payments.application.service.OrderStateConflict;
import com.horus.bap.payments.application.service.ProxyLookupAlreadyConfirmed;
import com.horus.bap.payments.application.service.ProxyLookupExpired;
import com.horus.bap.payments.application.service.ProxyLookupNotFound;
import jakarta.servlet.http.HttpServletRequest;
import java.util.List;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.ExceptionHandler;
import org.springframework.web.bind.annotation.RestControllerAdvice;

@RestControllerAdvice
class OrderErrors {

    private final ProblemAdvice problems;

    OrderErrors(ProblemAdvice problems) {
        this.problems = problems;
    }

    @ExceptionHandler(OrderNotFound.class)
    ResponseEntity<ProblemBody> notFound(OrderNotFound e, HttpServletRequest r) {
        return problems.problem(ProblemException.notFound("ORDER_NOT_FOUND", e.getMessage()), r);
    }

    @ExceptionHandler(OrderStateConflict.class)
    ResponseEntity<ProblemBody> conflict(OrderStateConflict e, HttpServletRequest r) {
        return problems.problem(ProblemException.conflict("ORDER_STATE_CONFLICT", e.getMessage()), r);
    }

    @ExceptionHandler(ControlVersionConflict.class)
    ResponseEntity<ProblemBody> versionConflict(ControlVersionConflict e, HttpServletRequest r) {
        return problems.problem(new ProblemException(412, "VERSION_CONFLICT", "Precondition failed", e.getMessage()), r);
    }

    @ExceptionHandler(BlockNotFound.class)
    ResponseEntity<ProblemBody> blockNotFound(BlockNotFound e, HttpServletRequest r) {
        return problems.problem(ProblemException.notFound("BLOCK_NOT_FOUND", e.getMessage()), r);
    }

    @ExceptionHandler(BlockAlreadyInForce.class)
    ResponseEntity<ProblemBody> blockAlreadyInForce(BlockAlreadyInForce e, HttpServletRequest r) {
        return problems.problem(ProblemException.conflict("BLOCK_ALREADY_IN_FORCE", e.getMessage()), r);
    }

    @ExceptionHandler(BlockStateConflict.class)
    ResponseEntity<ProblemBody> blockStateConflict(BlockStateConflict e, HttpServletRequest r) {
        return problems.problem(ProblemException.conflict("BLOCK_STATE_CONFLICT", e.getMessage()), r);
    }

    @ExceptionHandler(com.horus.bap.payments.application.service.BankLimitChangeNotFound.class)
    ResponseEntity<ProblemBody> bankLimitChangeNotFound(com.horus.bap.payments.application.service.BankLimitChangeNotFound e,
                                                        HttpServletRequest r) {
        return problems.problem(ProblemException.notFound("BANK_LIMIT_CHANGE_NOT_FOUND", e.getMessage()), r);
    }

    @ExceptionHandler(com.horus.bap.payments.application.service.BankLimitChangeStateConflict.class)
    ResponseEntity<ProblemBody> bankLimitChangeStateConflict(
            com.horus.bap.payments.application.service.BankLimitChangeStateConflict e, HttpServletRequest r) {
        return problems.problem(ProblemException.conflict("BANK_LIMIT_CHANGE_STATE_CONFLICT", e.getMessage()), r);
    }

    @ExceptionHandler(com.horus.bap.payments.application.service.CallBackHoldNotFound.class)
    ResponseEntity<ProblemBody> callBackHoldNotFound(com.horus.bap.payments.application.service.CallBackHoldNotFound e, HttpServletRequest r) {
        return problems.problem(ProblemException.notFound("CALLBACK_HOLD_NOT_FOUND", e.getMessage()), r);
    }

    @ExceptionHandler(com.horus.bap.payments.application.service.CallBackHoldStateConflict.class)
    ResponseEntity<ProblemBody> callBackHoldStateConflict(com.horus.bap.payments.application.service.CallBackHoldStateConflict e,
                                                          HttpServletRequest r) {
        return problems.problem(ProblemException.conflict("CALLBACK_HOLD_STATE_CONFLICT", e.getMessage()), r);
    }

    @ExceptionHandler(com.horus.bap.payments.application.service.CallBackHoldSelfDecision.class)
    ResponseEntity<ProblemBody> callBackHoldSelfDecision(com.horus.bap.payments.application.service.CallBackHoldSelfDecision e,
                                                         HttpServletRequest r) {
        return problems.problem(new ProblemException(403, "OPERATOR_IS_PARTY", "Forbidden", e.getMessage()), r);
    }

    @ExceptionHandler(com.horus.bap.payments.application.service.KillSwitchChangeNotFound.class)
    ResponseEntity<ProblemBody> killSwitchChangeNotFound(com.horus.bap.payments.application.service.KillSwitchChangeNotFound e,
                                                         HttpServletRequest r) {
        return problems.problem(ProblemException.notFound("KILL_SWITCH_CHANGE_NOT_FOUND", e.getMessage()), r);
    }

    @ExceptionHandler(com.horus.bap.payments.application.service.KillSwitchChangeStateConflict.class)
    ResponseEntity<ProblemBody> killSwitchChangeStateConflict(
            com.horus.bap.payments.application.service.KillSwitchChangeStateConflict e, HttpServletRequest r) {
        return problems.problem(ProblemException.conflict("KILL_SWITCH_CHANGE_STATE_CONFLICT", e.getMessage()), r);
    }

    @ExceptionHandler(FourEyesViolation.class)
    ResponseEntity<ProblemBody> fourEyes(FourEyesViolation e, HttpServletRequest r) {
        return problems.problem(ProblemException.unprocessable("FOUR_EYES_REQUIRED", "Four-eyes approval required", e.getMessage()), r);
    }

    @ExceptionHandler(LimitExceeded.class)
    ResponseEntity<ProblemBody> limitExceeded(LimitExceeded e, HttpServletRequest r) {
        // The code stays LIMIT_EXCEEDED for every limit; the violation says which one refused (#628).
        return problems.problem(new ProblemException(422, "LIMIT_EXCEEDED",
                e.kind() == LimitExceeded.Kind.DAILY_LIMIT_EXCEEDED ? "Daily limit exceeded" : "Limit for one payment exceeded", e.getMessage(),
                List.of(new ProblemBody.Violation("amount", e.kind().name(), e.getMessage()))), r);
    }

    @ExceptionHandler(LimitReservationNotFound.class)
    ResponseEntity<ProblemBody> limitReservationNotFound(LimitReservationNotFound e, HttpServletRequest r) {
        return problems.problem(ProblemException.notFound("LIMIT_RESERVATION_NOT_FOUND", e.getMessage()), r);
    }

    @ExceptionHandler(ProxyLookupNotFound.class)
    ResponseEntity<ProblemBody> proxyLookupNotFound(ProxyLookupNotFound e, HttpServletRequest r) {
        return problems.problem(ProblemException.notFound("PROXY_LOOKUP_NOT_FOUND", e.getMessage()), r);
    }

    @ExceptionHandler(ProxyLookupAlreadyConfirmed.class)
    ResponseEntity<ProblemBody> proxyLookupAlreadyConfirmed(ProxyLookupAlreadyConfirmed e, HttpServletRequest r) {
        return problems.problem(ProblemException.conflict("PROXY_LOOKUP_ALREADY_CONFIRMED", e.getMessage()), r);
    }

    @ExceptionHandler(ProxyLookupExpired.class)
    ResponseEntity<ProblemBody> proxyLookupExpired(ProxyLookupExpired e, HttpServletRequest r) {
        return problems.problem(ProblemException.conflict("PROXY_LOOKUP_EXPIRED", e.getMessage()), r);
    }

    @ExceptionHandler(FastParticipantNotFound.class)
    ResponseEntity<ProblemBody> fastParticipantNotFound(FastParticipantNotFound e, HttpServletRequest r) {
        return problems.problem(ProblemException.notFound("FAST_PARTICIPANT_NOT_FOUND", e.getMessage()), r);
    }

    @ExceptionHandler(AccountNotFound.class)
    ResponseEntity<ProblemBody> accountNotFound(AccountNotFound e, HttpServletRequest r) {
        return problems.problem(ProblemException.notFound("ACCOUNT_NOT_FOUND", e.getMessage()), r);
    }

    @ExceptionHandler(CoreUnavailable.class)
    ResponseEntity<ProblemBody> coreUnavailable(CoreUnavailable e, HttpServletRequest r) {
        return problems.problem(ProblemException.unavailable("CORE_UNAVAILABLE", "The bank's core did not answer; try again."), r);
    }

    @ExceptionHandler(BillerNotFound.class)
    ResponseEntity<ProblemBody> billerNotFound(BillerNotFound e, HttpServletRequest r) {
        return problems.problem(ProblemException.notFound("BILLER_NOT_FOUND", e.getMessage()), r);
    }

    @ExceptionHandler(IllegalArgumentException.class)
    ResponseEntity<ProblemBody> invalid(IllegalArgumentException e, HttpServletRequest r) {
        return problems.problem(ProblemException.validation("body", e.getMessage()), r);
    }
}
