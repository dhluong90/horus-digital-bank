package com.horus.bap.paymentsbff.adapter.in.web;

import com.horus.bap.commons.web.ProblemAdvice;
import com.horus.bap.commons.web.ProblemBody;
import com.horus.bap.commons.web.ProblemException;
import com.horus.bap.paymentsbff.application.port.out.PaymentProcess.Refused;
import com.horus.bap.paymentsbff.application.port.out.PaymentProcess.Unavailable;
import com.horus.bap.paymentsbff.application.port.out.StepUpGateway;
import com.horus.bap.paymentsbff.domain.model.RefusalWording;
import jakarta.servlet.http.HttpServletRequest;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.ExceptionHandler;
import org.springframework.web.bind.annotation.RestControllerAdvice;

@RestControllerAdvice
class BffErrors {

    private static final Logger LOG = LoggerFactory.getLogger(BffErrors.class);

    private final ProblemAdvice problems;

    BffErrors(ProblemAdvice problems) {
        this.problems = problems;
    }

    @ExceptionHandler(Refused.class)
    ResponseEntity<ProblemBody> refused(Refused e, HttpServletRequest r) {
        // One choke point: a code outside the BFF's own list is shown as PAYMENT_DECLINED with the generic text. The message of a
        // Refused is written by the BFF (adapters never copy upstream text into it), and fixed wording for the code wins over it.
        String code = RefusalWording.channelCode(e.code());
        String detail = RefusalWording.isChannelCode(e.code()) ? RefusalWording.wordingFor(code).orElse(e.getMessage()) : RefusalWording.GENERIC;
        ResponseEntity<ProblemBody> out = problems.problem(
                new ProblemException(e.status(), code, e.status() == 422 ? "Unprocessable" : "Request refused", detail), r);
        if (e.retryAfterSeconds() == null) {
            return out;
        }
        return ResponseEntity.status(out.getStatusCode()).headers(out.getHeaders()).header("Retry-After", String.valueOf(e.retryAfterSeconds()))
                .body(out.getBody());
    }

    @ExceptionHandler(Unavailable.class)
    ResponseEntity<ProblemBody> unavailable(Unavailable e, HttpServletRequest r) {
        // The cause class and the status-only message, never an upstream body: the 503 the customer sees must be explainable in the log.
        Throwable cause = e.getCause();
        LOG.warn("{} {} answered 503: {} (cause {})", r.getMethod(), r.getRequestURI(), e.getMessage(),
                cause == null ? "none" : cause.getClass().getName());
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
        // The text comes from the BFF only; iam's own text is never carried.
        String code = RefusalWording.channelCode(e.code());
        String detail = RefusalWording.wordingFor(code).orElse(RefusalWording.isChannelCode(e.code())
                ? "The confirmation was not accepted. Check it and try again." : RefusalWording.GENERIC);
        return problems.problem(new ProblemException(e.status(), code, title, detail), r);
    }

    @ExceptionHandler(StepUpGateway.Unavailable.class)
    ResponseEntity<ProblemBody> stepUpUnavailable(StepUpGateway.Unavailable e, HttpServletRequest r) {
        return problems.problem(ProblemException.unavailable("SERVICE_UNAVAILABLE",
                "We cannot confirm it's you right now. Nothing was changed; try again shortly."), r);
    }
}
