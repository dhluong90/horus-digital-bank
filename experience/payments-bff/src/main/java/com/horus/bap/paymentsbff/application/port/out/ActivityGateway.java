package com.horus.bap.paymentsbff.application.port.out;

import tools.jackson.databind.JsonNode;

/**
 * The payments service: alerts, recalls, activity and receipts (#319 to #322). Each call names the tenant and the customer the
 * session belongs to; payments answers for that customer only. The answers are payments' own JSON, handed on with the wording this
 * service adds; a failure is an upstream error already turned into a BFF error.
 */
public interface ActivityGateway {

    JsonNode alerts(String tenantId, String customerId, String cursor, Integer limit);

    /** @param stepUpToken the customer's one-time token, when payments asked for step-up; @param deviceId the session's device, or null */
    JsonNode requestRecall(String tenantId, String customerId, String idempotencyKey, String paymentId, String reason, String evidence,
                           String stepUpToken, String deviceId);

    /** The reasons the customer may choose and the limits of the form, as payments lists them. */
    JsonNode recallReasons(String tenantId, String customerId);

    JsonNode recallOf(String tenantId, String customerId, String paymentId);

    JsonNode activity(String tenantId, String customerId, String accountId, String cursor, Integer limit);

    JsonNode entry(String tenantId, String customerId, String accountId, String reference);

    JsonNode receipt(String tenantId, String customerId, String paymentId, String deviceId);
}
