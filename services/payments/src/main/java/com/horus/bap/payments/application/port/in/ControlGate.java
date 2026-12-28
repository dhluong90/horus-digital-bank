package com.horus.bap.payments.application.port.in;

import java.util.Optional;

/**
 * Asked before a new order exists, and before a released one is sent (#701): may this customer make a payment of this type now? It reads only, and it fails closed: a
 * caller that cannot get an answer must refuse the order.
 */
public interface ControlGate {

    /** Why a new order is refused. {@code code} is the contract code; {@code message} is plain words and names no control. */
    record Refusal(String code, String message) {}

    /** The refusal in force, or empty when nothing stops the order. */
    Optional<Refusal> refusal(String tenantId, String partyId, String paymentType);
}
