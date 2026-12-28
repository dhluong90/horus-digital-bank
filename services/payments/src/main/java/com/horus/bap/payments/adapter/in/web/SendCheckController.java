package com.horus.bap.payments.adapter.in.web;

import com.horus.bap.commons.web.Caller;
import com.horus.bap.commons.web.ProblemException;
import com.horus.bap.payments.adapter.in.web.Dtos.MoneyDto;
import com.horus.bap.payments.application.port.in.LimitUseCase;
import com.horus.bap.payments.application.port.in.LimitUseCase.SendLimits;
import com.horus.bap.payments.application.port.in.OrderV2UseCase;
import com.horus.bap.payments.application.service.LimitReservationLapsed;
import com.horus.bap.payments.domain.model.v2.PaymentOrderV2;
import java.time.Instant;
import org.springframework.security.access.prepost.PreAuthorize;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;

/** The one question of the process before a payment that waited is sent: does it still fit, and until when may it go (#716). */
@RestController
class SendCheckController {

    /** {@code validUntil} is the end of the accepted rate; absent for a payment without one. */
    record SendCheckDto(String paymentId, boolean fitsLimits, String reasonCode, MoneyDto countedToday, Instant validUntil) {
    }

    private final OrderV2UseCase orders;
    private final LimitUseCase limits;

    SendCheckController(OrderV2UseCase orders, LimitUseCase limits) {
        this.orders = orders;
        this.limits = limits;
    }

    @GetMapping("/api/v2/payment-orders/{paymentId}/send-check")
    @PreAuthorize("hasAuthority('SCOPE_svc:payments.read')")
    SendCheckDto check(@PathVariable String paymentId, @RequestParam String limitReservationId, @RequestParam(required = false) String channel) {
        String tenantId = Caller.current().tenantId();
        PaymentOrderV2 order = orders.get(tenantId, paymentId).order();
        try {
            SendLimits answer = limits.checkBeforeSending(tenantId, paymentId, order.partyId(), limitReservationId, channel);
            return new SendCheckDto(paymentId, answer.refusal() == null, answer.refusal() == null ? null : answer.refusal().name(),
                    MoneyDto.of(answer.counted()), orders.rateEndsAt(order).orElse(null));
        } catch (LimitReservationLapsed e) {
            throw ProblemException.conflict("PAYMENT_STATE_CONFLICT", e.getMessage());
        }
    }
}
