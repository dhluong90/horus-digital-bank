package com.horus.bap.paymentsbff.adapter.in.web;

import com.horus.bap.commons.web.ProblemAdvice;
import com.horus.bap.commons.web.ProblemBody;
import com.horus.bap.commons.web.ProblemException;
import com.horus.bap.paymentsbff.application.port.out.PaymentProcess.Refused;
import com.horus.bap.paymentsbff.application.port.out.PaymentProcess.Unavailable;
import com.horus.bap.paymentsbff.application.port.out.StepUpGateway;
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

    @ExceptionHandler(StepUpGateway.Refused.class)
    ResponseEntity<ProblemBody> stepUpRefused(StepUpGateway.Refused e, HttpServletRequest r) {
        String title = switch (e.status()) {
            case 404 -> "Not found";
            case 409 -> "Conflict";
            case 423 -> "Locked";
            case 429 -> "Too many requests";
            default -> "Unprocessable";
        };
        return problems.problem(new ProblemException(e.status(), e.code(), title, e.getMessage()), r);
    }

    @ExceptionHandler(StepUpGateway.Unavailable.class)
    ResponseEntity<ProblemBody> stepUpUnavailable(StepUpGateway.Unavailable e, HttpServletRequest r) {
        return problems.problem(ProblemException.unavailable("SERVICE_UNAVAILABLE",
                "We cannot confirm it's you right now. Nothing was changed; try again shortly."), r);
    }
}
