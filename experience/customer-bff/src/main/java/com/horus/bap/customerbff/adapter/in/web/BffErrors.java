package com.horus.bap.customerbff.adapter.in.web;

import com.horus.bap.commons.web.ProblemAdvice;
import com.horus.bap.commons.web.ProblemBody;
import com.horus.bap.commons.web.ProblemException;
import com.horus.bap.customerbff.application.port.out.IdentityProvider.InvalidCredentialsException;
import com.horus.bap.customerbff.application.port.out.LedgerAccounts.LedgerUnavailableException;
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

    @ExceptionHandler(InvalidCredentialsException.class)
    ResponseEntity<ProblemBody> invalidCredentials(InvalidCredentialsException e, HttpServletRequest r) {
        return problems.problem(new ProblemException(401, "INVALID_CREDENTIALS", "Unauthorised", e.getMessage()), r);
    }

    @ExceptionHandler(LedgerUnavailableException.class)
    ResponseEntity<ProblemBody> ledgerDown(LedgerUnavailableException e, HttpServletRequest r) {
        return problems.problem(ProblemException.unavailable("CORE_UNAVAILABLE",
                "Your balances are not available right now. Nothing was changed; try again shortly."), r);
    }
}
