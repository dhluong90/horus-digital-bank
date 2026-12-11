package com.horus.bap.payments.adapter.in.web;

import com.horus.bap.commons.web.ProblemAdvice;
import com.horus.bap.commons.web.ProblemBody;
import com.horus.bap.commons.web.ProblemException;
import com.horus.bap.payments.application.service.NameCheckRequired;
import com.horus.bap.payments.application.service.OwnBankNameUnavailable;
import com.horus.bap.payments.application.service.PaymentMethodUnknown;
import com.horus.bap.payments.application.service.ProxyLookupHubTimeout;
import com.horus.bap.payments.application.service.ProxyLookupHubUnavailable;
import com.horus.bap.payments.application.service.ProxyLookupMismatch;
import com.horus.bap.payments.application.service.ProxyLookupRateLimited;
import com.horus.bap.payments.application.service.ProxyNotFound;
import com.horus.bap.payments.application.service.QrAmountMismatch;
import com.horus.bap.payments.application.service.QrExpired;
import com.horus.bap.payments.application.service.QrProxyTypeUnsupported;
import com.horus.bap.payments.application.service.QrReferenceMismatch;
import com.horus.bap.payments.domain.model.qr.QrPayloadInvalid;
import jakarta.servlet.http.HttpServletRequest;
import java.util.List;
import org.springframework.http.HttpHeaders;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.ExceptionHandler;
import org.springframework.web.bind.annotation.RestControllerAdvice;

/**
 * Problem answers of the proxy and QR lookup controls (#364). Every {@code detail} and violation message here is a fixed text: none
 * repeats a proxy value, a QR payload, a merchant name or a payee name, and none lists the proxy types the bank supports.
 */
@RestControllerAdvice
class ProxyLookupErrors {

    static final String NOT_FOUND_DETAIL = "No registered name was found for this proxy.";
    static final String QR_INVALID_DETAIL = "The QR code could not be read.";
    static final String QR_UNSUPPORTED_DETAIL = "This QR code type is not supported.";
    static final String RATE_LIMITED_DETAIL = "Too many lookups. Try again shortly.";
    static final String HUB_TIMEOUT_DETAIL = "The name could not be checked in time. Nothing was sent. Try again.";
    static final String HUB_UNAVAILABLE_DETAIL = "The name could not be checked now. Nothing was sent. Try again shortly.";
    static final String OWN_NAME_DETAIL = "No name can be shown for this account.";
    static final String MISMATCH_DETAIL = "The proxy lookup does not belong to this payment.";
    static final String NAME_CHECK_DETAIL = "This payment needs a confirmed name check.";
    static final String METHOD_UNKNOWN_DETAIL = "This payment method cannot resolve a proxy.";

    private final ProblemAdvice problems;

    ProxyLookupErrors(ProblemAdvice problems) {
        this.problems = problems;
    }

    @ExceptionHandler(ProxyNotFound.class)
    ResponseEntity<ProblemBody> proxyNotFound(ProxyNotFound e, HttpServletRequest r) {
        return problems.problem(ProblemException.unprocessable("PROXY_NOT_FOUND", "Proxy not found", NOT_FOUND_DETAIL), r);
    }

    @ExceptionHandler(QrPayloadInvalid.class)
    ResponseEntity<ProblemBody> qrInvalid(QrPayloadInvalid e, HttpServletRequest r) {
        String reason = e.reason().name();
        return problems.problem(new ProblemException(422, "QR_PAYLOAD_INVALID", "QR payload invalid", QR_INVALID_DETAIL,
            List.of(new ProblemBody.Violation("qrPayload", reason, QR_INVALID_DETAIL))), r);
    }

    @ExceptionHandler(QrProxyTypeUnsupported.class)
    ResponseEntity<ProblemBody> qrUnsupported(QrProxyTypeUnsupported e, HttpServletRequest r) {
        return problems.problem(ProblemException.unprocessable("QR_PROXY_TYPE_UNSUPPORTED", "QR type not supported",
            QR_UNSUPPORTED_DETAIL), r);
    }

    @ExceptionHandler(QrExpired.class)
    ResponseEntity<ProblemBody> qrExpired(QrExpired e, HttpServletRequest r) {
        return problems.problem(ProblemException.unprocessable("QR_EXPIRED", "QR expired", "This QR code has expired."), r);
    }

    @ExceptionHandler(QrAmountMismatch.class)
    ResponseEntity<ProblemBody> qrAmount(QrAmountMismatch e, HttpServletRequest r) {
        return problems.problem(ProblemException.unprocessable("QR_AMOUNT_MISMATCH", "QR amount mismatch",
            "The amount is fixed by the QR code."), r);
    }

    @ExceptionHandler(QrReferenceMismatch.class)
    ResponseEntity<ProblemBody> qrReference(QrReferenceMismatch e, HttpServletRequest r) {
        return problems.problem(ProblemException.unprocessable("QR_REFERENCE_MISMATCH", "QR reference mismatch",
            "The reference is fixed by the QR code."), r);
    }

    @ExceptionHandler(PaymentMethodUnknown.class)
    ResponseEntity<ProblemBody> methodUnknown(PaymentMethodUnknown e, HttpServletRequest r) {
        return problems.problem(ProblemException.unprocessable("PAYMENT_METHOD_UNKNOWN", "Payment method unknown",
            METHOD_UNKNOWN_DETAIL), r);
    }

    @ExceptionHandler(ProxyLookupMismatch.class)
    ResponseEntity<ProblemBody> mismatch(ProxyLookupMismatch e, HttpServletRequest r) {
        return problems.problem(ProblemException.unprocessable("PROXY_LOOKUP_MISMATCH", "Proxy lookup mismatch", MISMATCH_DETAIL), r);
    }

    @ExceptionHandler(NameCheckRequired.class)
    ResponseEntity<ProblemBody> nameCheckRequired(NameCheckRequired e, HttpServletRequest r) {
        return problems.problem(ProblemException.unprocessable("NAME_CHECK_REQUIRED", "Name check required", NAME_CHECK_DETAIL), r);
    }

    @ExceptionHandler(ProxyLookupRateLimited.class)
    ResponseEntity<ProblemBody> rateLimited(ProxyLookupRateLimited e, HttpServletRequest r) {
        ResponseEntity<ProblemBody> answer = problems.problem(
            new ProblemException(429, "PROXY_LOOKUP_RATE_LIMITED", "Too many requests", RATE_LIMITED_DETAIL), r);
        return ResponseEntity.status(answer.getStatusCode())
            .headers(answer.getHeaders())
            .header(HttpHeaders.RETRY_AFTER, Long.toString(e.retryAfterSeconds()))
            .body(answer.getBody());
    }

    @ExceptionHandler(ProxyLookupHubTimeout.class)
    ResponseEntity<ProblemBody> hubTimeout(ProxyLookupHubTimeout e, HttpServletRequest r) {
        return problems.problem(new ProblemException(504, "HUB_TIMEOUT", "Gateway timeout", HUB_TIMEOUT_DETAIL), r);
    }

    @ExceptionHandler(ProxyLookupHubUnavailable.class)
    ResponseEntity<ProblemBody> hubUnavailable(ProxyLookupHubUnavailable e, HttpServletRequest r) {
        return problems.problem(ProblemException.unavailable("HUB_UNAVAILABLE", HUB_UNAVAILABLE_DETAIL), r);
    }

    /** Unknown, closed, credit-blocked and nameless accounts all land here: one status, one code, one text. */
    @ExceptionHandler(OwnBankNameUnavailable.class)
    ResponseEntity<ProblemBody> ownNameUnavailable(OwnBankNameUnavailable e, HttpServletRequest r) {
        return problems.problem(ProblemException.unprocessable("ACCOUNT_NAME_UNAVAILABLE", "Account name unavailable", OWN_NAME_DETAIL), r);
    }
}
