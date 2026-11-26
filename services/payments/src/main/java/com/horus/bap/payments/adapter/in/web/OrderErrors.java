package com.horus.bap.payments.adapter.in.web;

import com.horus.bap.commons.web.ProblemAdvice;
import com.horus.bap.commons.web.ProblemBody;
import com.horus.bap.commons.web.ProblemException;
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

    @ExceptionHandler(IllegalArgumentException.class)
    ResponseEntity<ProblemBody> invalid(IllegalArgumentException e, HttpServletRequest r) {
        return problems.problem(ProblemException.validation("body", e.getMessage()), r);
    }
}
