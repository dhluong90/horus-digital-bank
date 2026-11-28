package com.horus.bap.ledger.adapter.in.web;

import com.horus.bap.commons.web.ProblemAdvice;
import com.horus.bap.commons.web.ProblemBody;
import com.horus.bap.commons.web.ProblemException;
import com.horus.bap.ledger.application.service.CoreClosed;
import com.horus.bap.ledger.application.service.CoreDown;
import com.horus.bap.ledger.application.service.HoldConflict;
import com.horus.bap.ledger.application.service.InsufficientFunds;
import com.horus.bap.ledger.application.service.NotFound;
import jakarta.servlet.http.HttpServletRequest;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.ExceptionHandler;
import org.springframework.web.bind.annotation.RestControllerAdvice;

/** Maps the ledger's business failures to problem responses. */
@RestControllerAdvice
class LedgerErrors {

    private final ProblemAdvice problems;

    LedgerErrors(ProblemAdvice problems) {
        this.problems = problems;
    }

    @ExceptionHandler(NotFound.class)
    ResponseEntity<ProblemBody> notFound(NotFound e, HttpServletRequest r) {
        return problems.problem(ProblemException.notFound(e.code(), e.getMessage()), r);
    }

    @ExceptionHandler(HoldConflict.class)
    ResponseEntity<ProblemBody> conflict(HoldConflict e, HttpServletRequest r) {
        return problems.problem(ProblemException.conflict("HOLD_STATE_CONFLICT", e.getMessage()), r);
    }

    @ExceptionHandler(InsufficientFunds.class)
    ResponseEntity<ProblemBody> insufficient(InsufficientFunds e, HttpServletRequest r) {
        return problems.problem(ProblemException.unprocessable("INSUFFICIENT_FUNDS", "Insufficient funds",
                "The account's available balance does not cover the amount."), r);
    }

    @ExceptionHandler(CoreDown.class)
    ResponseEntity<ProblemBody> coreDown(CoreDown e, HttpServletRequest r) {
        return problems.problem(ProblemException.unavailable("CORE_UNAVAILABLE",
                "The bank core is not available. Nothing was changed; retry later."), r);
    }

    @ExceptionHandler(CoreClosed.class)
    ResponseEntity<ProblemBody> coreClosed(CoreClosed e, HttpServletRequest r) {
        return problems.problem(ProblemException.unprocessable("CORE_CLOSED", "Core closed", e.getMessage()), r);
    }
}
