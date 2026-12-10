package com.horus.bap.paymentsbff.adapter.in.web;

import com.horus.bap.commons.web.ProblemAdvice;
import com.horus.bap.commons.web.ProblemBody;
import com.horus.bap.commons.web.ProblemException;
import com.horus.bap.paymentsbff.application.port.out.PaymentProcess.Refused;
import com.horus.bap.paymentsbff.application.port.out.PaymentProcess.Unavailable;
import jakarta.servlet.http.HttpServletRequest;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.ExceptionHandler;
import org.springframework.web.bind.annotation.RestControllerAdvice;

@RestControllerAdvice
class BffErrors {

    private final ProblemAdvice problems;

    BffErrors(ProblemAdvice problems) {
        this.problems = problems;
    }

    @ExceptionHandler(Refused.class)
    ResponseEntity<ProblemBody> refused(Refused e, HttpServletRequest r) {
        ResponseEntity<ProblemBody> out = problems.problem(
                new ProblemException(e.status(), e.code(), e.status() == 422 ? "Unprocessable" : "Request refused", e.getMessage()), r);
        if (e.retryAfterSeconds() == null) {
            return out;
        }
        return ResponseEntity.status(out.getStatusCode()).headers(out.getHeaders()).header("Retry-After", String.valueOf(e.retryAfterSeconds()))
                .body(out.getBody());
    }

    @ExceptionHandler(Unavailable.class)
    ResponseEntity<ProblemBody> unavailable(Unavailable e, HttpServletRequest r) {
        return problems.problem(ProblemException.unavailable("SERVICE_UNAVAILABLE",
                "Payments are not available right now. Nothing was sent; try again shortly."), r);
    }
}
