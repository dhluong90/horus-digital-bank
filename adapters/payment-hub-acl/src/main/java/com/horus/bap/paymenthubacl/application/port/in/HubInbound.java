package com.horus.bap.paymenthubacl.application.port.in;

import com.horus.bap.paymenthubacl.domain.model.CreditAdvice;
import com.horus.bap.paymenthubacl.domain.model.HubMessage;
import com.horus.bap.paymenthubacl.domain.model.MandateNotice;
import com.horus.bap.paymenthubacl.domain.model.RecallAnswer;
import com.horus.bap.paymenthubacl.domain.model.TrackingUpdate;

/**
 * Where hub messages enter the ACL: a webhook, a queue listener, the poller or the simulated hub. Each call stores the
 * hub message id in the inbox, the message-log entry and the outbox event in one transaction; only after it returns may
 * the hub be acknowledged. A message seen before is a no-op.
 */
public interface HubInbound {

    /** @return false when the message was a duplicate or names no known payment */
    boolean receive(String tenantId, HubMessage message);

    boolean receive(String tenantId, RecallAnswer answer);

    /** An inbound credit advice: one {@code payment-hub.credit.received.v1} event, once per hub message id. @return false for a duplicate */
    boolean receive(String tenantId, CreditAdvice advice);

    /**
     * A mandate request, a mandate change or a debit advice: one {@code payment-hub.mandate.*} or {@code payment-hub.debit.advised}
     * event keyed {@code tenantId:mandateId}, once per hub message id. @return false for a duplicate
     */
    boolean receive(String tenantId, MandateNotice notice);

    /** A tracking step of an overseas payment: one {@code payment-hub.payment.tracked.v1} event, once per hub message id. @return false for a duplicate or an unknown payment */
    boolean receive(String tenantId, TrackingUpdate update);
}
