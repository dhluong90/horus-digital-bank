package com.horus.bap.payments.adapter.out.outbox;

import com.horus.bap.commons.events.Outbox;
import com.horus.bap.payments.application.port.out.MoneyLockEvents;
import com.horus.bap.payments.domain.model.MoneyLock;
import java.util.LinkedHashMap;
import java.util.Map;

/** {@code payments.money-lock.<change>.v1}: ids, amount and status; never the step-up token. */
public class OutboxMoneyLockEvents implements MoneyLockEvents {

    private final Outbox outbox;

    public OutboxMoneyLockEvents(Outbox outbox) {
        this.outbox = outbox;
    }

    @Override
    public void locked(MoneyLock l, String correlationId) {
        outbox.append(l.tenantId(), "payments.money-lock.locked.v1", l.lockId(), correlationId, null, data(l, null));
    }

    @Override
    public void unlockRequested(MoneyLock l, String correlationId) {
        outbox.append(l.tenantId(), "payments.money-lock.unlock-requested.v1", l.lockId(), correlationId, null, data(l, null));
    }

    @Override
    public void unlockCancelled(MoneyLock l, String correlationId) {
        outbox.append(l.tenantId(), "payments.money-lock.unlock-cancelled.v1", l.lockId(), correlationId, null, data(l, null));
    }

    @Override
    public void released(MoneyLock l, String releasedBy, String correlationId) {
        outbox.append(l.tenantId(), "payments.money-lock.released.v1", l.lockId(), correlationId, null, data(l, releasedBy));
    }

    private static Map<String, Object> data(MoneyLock l, String releasedBy) {
        Map<String, Object> d = new LinkedHashMap<>();
        d.put("lockId", l.lockId());
        d.put("partyId", l.partyId());
        d.put("accountId", l.accountId());
        d.put("amount", Map.of("currency", l.amount().currency().getCurrencyCode(), "amountMinor", l.amount().minorUnits()));
        d.put("status", l.status().name());
        if (l.unlockAt() != null) {
            d.put("unlockAt", l.unlockAt().toString());
        }
        if (l.unlockAuthRef() != null) {
            d.put("authorisationRef", l.unlockAuthRef());
        }
        if (releasedBy != null) {
            d.put("releasedBy", releasedBy);
        }
        return d;
    }
}
