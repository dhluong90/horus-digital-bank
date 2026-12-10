package com.horus.bap.iam.adapter.in.web;

import com.horus.bap.commons.web.ProblemAdvice;
import com.horus.bap.commons.web.ProblemBody;
import com.horus.bap.commons.web.ProblemException;
import com.horus.bap.iam.application.service.DeviceNotFound;
import com.horus.bap.iam.application.service.StepUpRefused;
import jakarta.servlet.http.HttpServletRequest;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.ExceptionHandler;
import org.springframework.web.bind.annotation.RestControllerAdvice;

@RestControllerAdvice
class IamErrors {

    private final ProblemAdvice problems;

    IamErrors(ProblemAdvice problems) {
        this.problems = problems;
    }

    @ExceptionHandler(DeviceNotFound.class)
    ResponseEntity<ProblemBody> notFound(DeviceNotFound e, HttpServletRequest r) {
        return problems.problem(ProblemException.notFound(e.code(), e.getMessage()), r);
    }

    @ExceptionHandler(StepUpRefused.class)
    ResponseEntity<ProblemBody> stepUp(StepUpRefused e, HttpServletRequest r) {
        String title = switch (e.status()) {
            case 404 -> "Not found";
            case 409 -> "Conflict";
            case 423 -> "Locked";
            case 429 -> "Too many requests";
            default -> "Unprocessable";
        };
        return problems.problem(new ProblemException(e.status(), e.code(), title, e.getMessage()), r);
    }
}
