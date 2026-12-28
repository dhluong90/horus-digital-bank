package com.horus.bap.paymentprocess.adapter.in.web;

import com.horus.bap.commons.web.ProblemAdvice;
import com.horus.bap.commons.web.ProblemBody;
import com.horus.bap.commons.web.ProblemException;
import com.horus.bap.paymentprocess.application.port.out.DownstreamUnavailableException;
import com.horus.bap.paymentprocess.application.port.out.NameCheckUnavailableException;
import com.horus.bap.paymentprocess.application.service.CaseNotFound;
import com.horus.bap.paymentprocess.application.service.DuplicateRefusal;
import com.horus.bap.paymentprocess.application.service.PaymentFailure;
import com.horus.bap.paymentprocess.application.service.StepUpRefusal;
import jakarta.servlet.http.HttpServletRequest;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.ExceptionHandler;
import org.springframework.web.bind.annotation.RestControllerAdvice;

/** Maps the failures of this service to problem responses. */
@RestControllerAdvice
class PaymentErrors {

    private final ProblemAdvice problems;

    PaymentErrors(ProblemAdvice problems) {
        this.problems = problems;
    }

    @ExceptionHandler(PaymentFailure.class)
    ResponseEntity<ProblemBody> refused(PaymentFailure e, HttpServletRequest r) {
        return problems.problem(ProblemException.unprocessable(e.code(), "Unprocessable", e.getMessage()), r);
    }

    @ExceptionHandler(StepUpRefusal.class)
    ResponseEntity<ProblemBody> stepUp(StepUpRefusal e, HttpServletRequest r) {
        ProblemException p = switch (e.status()) {
            case 409 -> ProblemException.conflict(e.code(), e.getMessage());
            case 503 -> ProblemException.unavailable(e.code(), e.getMessage());
            default -> ProblemException.unprocessable(e.code(), "Unprocessable", e.getMessage());
        };
        return problems.problem(p, r);
    }

    @ExceptionHandler(DuplicateRefusal.class)
    ResponseEntity<ProblemBody> duplicate(DuplicateRefusal e, HttpServletRequest r) {
        return problems.problem(ProblemException.conflict(e.code(), e.getMessage()), r);
    }

    @ExceptionHandler(CaseNotFound.class)
    ResponseEntity<ProblemBody> notFound(CaseNotFound e, HttpServletRequest r) {
        return problems.problem(ProblemException.notFound("PAYMENT_NOT_FOUND", e.getMessage()), r);
    }

    @ExceptionHandler(NameCheckUnavailableException.class)
    ResponseEntity<ProblemBody> nameCheckUnavailable(NameCheckUnavailableException e, HttpServletRequest r) {
        return problems.problem(ProblemException.unavailable("NAME_CHECK_UNAVAILABLE",
                "The payee's name could not be checked. Nothing was started; retry shortly."), r);
    }

    @ExceptionHandler(DownstreamUnavailableException.class)
    ResponseEntity<ProblemBody> unavailable(DownstreamUnavailableException e, HttpServletRequest r) {
        return problems.problem(ProblemException.unavailable("DOWNSTREAM_UNAVAILABLE",
                "A service this payment needs is not available. Nothing was started; retry shortly."), r);
    }
}
