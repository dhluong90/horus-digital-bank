package com.horus.bap.paymenthubacl.application.port.in;

import com.horus.bap.paymenthubacl.domain.model.HubMessage;
import com.horus.bap.paymenthubacl.domain.model.RecallAnswer;

/**
 * Where hub messages enter the ACL: a webhook, a queue listener, the poller or the simulated hub. Each call stores the
 * hub message id in the inbox, the message-log entry and the outbox event in one transaction; only after it returns may
 * the hub be acknowledged. A message seen before is a no-op.
 */
public interface HubInbound {

    /** @return false when the message was a duplicate or names no known payment */
    boolean receive(String tenantId, HubMessage message);

    boolean receive(String tenantId, RecallAnswer answer);
}
