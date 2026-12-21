package com.horus.bap.paymentsbff.application.port.out;

import java.util.Map;
import tools.jackson.databind.JsonNode;

/** Overseas payments in {@code payments} (M6, #333 to #336): the firm quote, the corridors and the tracking, as payments answers them. */
public interface OverseasGateway {

    /** Asks for a firm quote; {@code body} carries what the customer chose, and the customer is the caller's, never the body's. */
    JsonNode quote(String tenantId, String customerId, Map<String, Object> body);

    JsonNode corridors(String tenantId, String customerId);

    /** The steps of the customer's own overseas payment; payments answers 404 for anything else. */
    JsonNode tracking(String tenantId, String customerId, String paymentId);
}
