package com.horus.bap.payments.adapter.in.web;

import com.horus.bap.commons.web.ProblemAdvice;
import com.horus.bap.commons.web.ProblemBody;
import com.horus.bap.commons.web.ProblemException;
import com.horus.bap.payments.application.service.BlockNotFound;
import com.horus.bap.payments.application.service.BlockStateConflict;
import com.horus.bap.payments.application.service.ControlVersionConflict;
import com.horus.bap.payments.application.service.FourEyesViolation;
import com.horus.bap.payments.application.service.LimitExceeded;
import com.horus.bap.payments.application.service.LimitReservationNotFound;
import com.horus.bap.payments.application.service.OrderNotFound;
import com.horus.bap.payments.application.service.OrderStateConflict;
import jakarta.servlet.http.HttpServletRequest;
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

    @ExceptionHandler(BlockStateConflict.class)
    ResponseEntity<ProblemBody> blockStateConflict(BlockStateConflict e, HttpServletRequest r) {
        return problems.problem(ProblemException.conflict("BLOCK_STATE_CONFLICT", e.getMessage()), r);
    }

    @ExceptionHandler(FourEyesViolation.class)
    ResponseEntity<ProblemBody> fourEyes(FourEyesViolation e, HttpServletRequest r) {
        return problems.problem(ProblemException.unprocessable("FOUR_EYES_REQUIRED", "Four-eyes approval required", e.getMessage()), r);
    }

    @ExceptionHandler(LimitExceeded.class)
    ResponseEntity<ProblemBody> limitExceeded(LimitExceeded e, HttpServletRequest r) {
        return problems.problem(ProblemException.unprocessable("LIMIT_EXCEEDED", "Daily limit exceeded", e.getMessage()), r);
    }

    @ExceptionHandler(LimitReservationNotFound.class)
    ResponseEntity<ProblemBody> limitReservationNotFound(LimitReservationNotFound e, HttpServletRequest r) {
        return problems.problem(ProblemException.notFound("LIMIT_RESERVATION_NOT_FOUND", e.getMessage()), r);
    }

    @ExceptionHandler(IllegalArgumentException.class)
    ResponseEntity<ProblemBody> invalid(IllegalArgumentException e, HttpServletRequest r) {
        return problems.problem(ProblemException.validation("body", e.getMessage()), r);
    }
}
