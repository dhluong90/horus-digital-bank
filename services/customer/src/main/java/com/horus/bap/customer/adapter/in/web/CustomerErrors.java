package com.horus.bap.customer.adapter.in.web;

import com.horus.bap.commons.web.ProblemAdvice;
import com.horus.bap.commons.web.ProblemBody;
import com.horus.bap.commons.web.ProblemException;
import com.horus.bap.customer.application.port.out.NotificationPort.NotifyRejectedException;
import com.horus.bap.customer.application.service.NotFound;
import com.horus.bap.customer.application.service.NotifyDown;
import com.horus.bap.customer.application.service.PayeeRefused;
import jakarta.servlet.http.HttpServletRequest;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.ExceptionHandler;
import org.springframework.web.bind.annotation.RestControllerAdvice;

@RestControllerAdvice
class CustomerErrors {

    private final ProblemAdvice problems;

    CustomerErrors(ProblemAdvice problems) {
        this.problems = problems;
    }

    @ExceptionHandler(NotFound.class)
    ResponseEntity<ProblemBody> notFound(NotFound e, HttpServletRequest r) {
        return problems.problem(ProblemException.notFound(e.code(), e.getMessage()), r);
    }

    @ExceptionHandler(PayeeRefused.class)
    ResponseEntity<ProblemBody> payeeRefused(PayeeRefused e, HttpServletRequest r) {
        return problems.problem(new ProblemException(e.status(), e.code(), e.status() == 409 ? "Conflict" : "Request refused", e.getMessage()), r);
    }

    @ExceptionHandler(NotifyDown.class)
    ResponseEntity<ProblemBody> notifyDown(NotifyDown e, HttpServletRequest r) {
        return problems.problem(ProblemException.unavailable("NOTIFY_UNAVAILABLE", e.getMessage()), r);
    }

    @ExceptionHandler(NotifyRejectedException.class)
    ResponseEntity<ProblemBody> notifyRejected(NotifyRejectedException e, HttpServletRequest r) {
        return problems.problem(ProblemException.unprocessable(e.code(), "Notification refused", e.getMessage()), r);
    }
}
