package com.horus.bap.payments.adapter.out.outbox;

import com.horus.bap.commons.events.Outbox;
import com.horus.bap.payments.application.port.out.OpsEvents;
import com.horus.bap.payments.domain.model.ops.MatchRun;
import com.horus.bap.payments.domain.model.ops.MoneyCase;
import com.horus.bap.payments.domain.model.ops.RepairCase;
import java.util.LinkedHashMap;
import java.util.Map;

/**
 * {@code payments.repair.<opened|prepared|approved|rejected>.v1}, {@code payments.money-case.raised.v1} and
 * {@code payments.match.completed.v1}. No customer data: ids, codes, amounts and the people's ids only.
 */
public class OutboxOpsEvents implements OpsEvents {

    private final Outbox outbox;

    public OutboxOpsEvents(Outbox outbox) {
        this.outbox = outbox;
    }

    @Override
    public void repairOpened(RepairCase c, String correlationId) {
        send("opened", c, correlationId, base(c));
    }

    @Override
    public void repairPrepared(RepairCase c, String correlationId) {
        Map<String, Object> d = base(c);
        d.put("action", c.preparedAction().name());
        d.put("preparedBy", c.preparedBy());
        send("prepared", c, correlationId, d);
    }

    @Override
    public void repairApproved(RepairCase c, String correlationId) {
        Map<String, Object> d = base(c);
        d.put("outcome", c.outcome().name());
        if (c.preparedAction() != null) {
            d.put("action", c.preparedAction().name());
            d.put("preparedBy", c.preparedBy());
        }
        if (c.decidedBy() != null) {
            d.put("decidedBy", c.decidedBy());
        }
        send("approved", c, correlationId, d);
    }

    @Override
    public void repairRejected(RepairCase c, String correlationId) {
        Map<String, Object> d = base(c);
        d.put("rejectCount", c.rejectCount());
        d.put("flaggedForSupervisor", c.flaggedForSupervisor());
        send("rejected", c, correlationId, d);
    }

    @Override
    public void moneyCaseRaised(MoneyCase c, String correlationId) {
        Map<String, Object> d = new LinkedHashMap<>();
        d.put("moneyCaseId", c.moneyCaseId());
        d.put("source", c.source().name());
        d.put("sourceRef", c.sourceRef());
        if (c.paymentId() != null) {
            d.put("paymentId", c.paymentId());
        }
        if (c.hubReference() != null) {
            d.put("hubReference", c.hubReference());
        }
        if (c.amountMinor() != null) {
            d.put("amount", Map.of("currency", c.currency(), "amountMinor", c.amountMinor()));
        }
        d.put("owner", c.owner());
        d.put("financeInvolved", c.financeInvolved());
        d.put("securityRaised", c.securityRaised());
        d.put("dueAt", c.dueAt().toString());
        outbox.append(c.tenantId(), "payments.money-case.raised.v1", c.moneyCaseId(), correlationId, null, d);
    }

    @Override
    public void matchCompleted(MatchRun r, String correlationId) {
        Map<String, Object> d = new LinkedHashMap<>();
        d.put("runId", r.runId());
        d.put("businessDate", r.businessDate().toString());
        d.put("revision", r.revision());
        d.put("dayStatus", r.dayStatus());
        d.put("matched", r.matched());
        d.put("mismatched", r.mismatched());
        d.put("hubOnly", r.hubOnly());
        d.put("oursOnlyExceptions", r.oursOnlyExceptions());
        d.put("totalsAgree", r.totalsAgree());
        outbox.append(r.tenantId(), "payments.match.completed.v1", r.runId(), correlationId, null, d);
    }

    private void send(String verb, RepairCase c, String correlationId, Map<String, Object> data) {
        outbox.append(c.tenantId(), "payments.repair." + verb + ".v1", c.caseId(), correlationId, null, data);
    }

    private static Map<String, Object> base(RepairCase c) {
        Map<String, Object> d = new LinkedHashMap<>();
        d.put("caseId", c.caseId());
        d.put("paymentId", c.paymentId());
        d.put("kind", c.kind());
        d.put("status", c.status().name());
        d.put("reasonCode", c.reasonCode());
        d.put("amount", Map.of("currency", c.currency(), "amountMinor", c.amountMinor()));
        return d;
    }
}
