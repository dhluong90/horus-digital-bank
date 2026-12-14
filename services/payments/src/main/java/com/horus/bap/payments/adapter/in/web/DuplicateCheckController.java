package com.horus.bap.payments.adapter.in.web;

import com.fasterxml.jackson.annotation.JsonInclude;
import com.horus.bap.commons.web.Caller;
import com.horus.bap.commons.web.ProblemException;
import com.horus.bap.payments.adapter.in.web.OrderV2Dtos.MoneyV2;
import com.horus.bap.payments.application.port.in.DuplicateCheckUseCase;
import com.horus.bap.payments.application.port.in.DuplicateCheckUseCase.Earlier;
import com.horus.bap.payments.config.DuplicateCheckProperties;
import java.time.Duration;
import java.time.Instant;
import java.util.regex.Pattern;
import org.springframework.security.access.prepost.PreAuthorize;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;

/**
 * Whether an order repeats an earlier payment of the same customer (api/openapi.yaml, payment-orders-v2). A read: the tenant comes from
 * the token, and the customer and debtor account from the stored order, never from the request.
 */
@RestController
@RequestMapping("/api/v2/payment-orders/{paymentId}/duplicate")
class DuplicateCheckController {

    private static final String READ = "hasAnyAuthority('SCOPE_payments:read', 'SCOPE_svc:payments.read')";
    private static final Pattern PAYMENT_ID = Pattern.compile("^pmt_[0-9A-Z]{26}$");

    private final DuplicateCheckUseCase duplicates;
    private final DuplicateCheckProperties props;

    DuplicateCheckController(DuplicateCheckUseCase duplicates, DuplicateCheckProperties props) {
        this.duplicates = duplicates;
        this.props = props;
    }

    @JsonInclude(JsonInclude.Include.NON_NULL)
    record EarlierDto(String paymentId, String paymentType, MoneyV2 amount, String payeeNameMasked, Instant createdAt) {
        static EarlierDto of(Earlier e) {
            return new EarlierDto(e.paymentId(), e.paymentType(), MoneyV2.of(e.amount()),
                    e.payeeNameMasked(), e.createdAt());
        }
    }

    @JsonInclude(JsonInclude.Include.NON_NULL)
    record DuplicateCheckDto(boolean duplicate, EarlierDto earlier) {
    }

    @GetMapping
    @PreAuthorize(READ)
    DuplicateCheckDto check(@PathVariable String paymentId, @RequestParam long windowSeconds) {
        if (!PAYMENT_ID.matcher(paymentId).matches()) {
            throw ProblemException.validation("paymentId", "is not a payment id");
        }
        if (windowSeconds < 1 || Duration.ofSeconds(windowSeconds).compareTo(props.maxWindow()) > 0) {
            throw ProblemException.validation("windowSeconds", "must be between 1 and " + props.maxWindow().toSeconds());
        }
        return duplicates.find(Caller.current().tenantId(), paymentId, Duration.ofSeconds(windowSeconds))
                .map(e -> new DuplicateCheckDto(true, EarlierDto.of(e))).orElse(new DuplicateCheckDto(false, null));
    }
}
