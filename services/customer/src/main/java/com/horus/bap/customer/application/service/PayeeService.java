package com.horus.bap.customer.application.service;

import com.horus.bap.customer.application.port.in.PayeeUseCase;
import com.horus.bap.customer.application.port.out.CustomerStore;
import com.horus.bap.customer.application.port.out.EventPublisher;
import com.horus.bap.customer.domain.model.Payee;
import java.time.Clock;
import java.time.Instant;
import java.util.LinkedHashMap;
import java.util.Map;
import java.util.function.Supplier;

/**
 * Add, rename and delete a customer's own payees. Every method runs inside the caller's transaction (the idempotent executor),
 * after the controller has spent the step-up outside any transaction. Each change writes an append-only audit row and an outbox
 * event in the same transaction.
 */
public class PayeeService implements PayeeUseCase {

    /** Limits that come from configuration (see PayeeProperties). */
    public record Limits(int maxPerCustomer, int maxNameLength) {
    }

    private final CustomerStore store;
    private final EventPublisher events;
    private final Clock clock;
    private final Supplier<String> payeeIds;
    private final Supplier<String> auditIds;
    private final Limits limits;

    public PayeeService(CustomerStore store, EventPublisher events, Clock clock, Supplier<String> payeeIds, Supplier<String> auditIds,
                        Limits limits) {
        this.store = store;
        this.events = events;
        this.clock = clock;
        this.payeeIds = payeeIds;
        this.auditIds = auditIds;
        this.limits = limits;
    }

    /** The name without edge blanks; refuses an empty name and control characters. */
    static String cleanName(String name) {
        String n = name == null ? "" : name.strip();
        if (n.isEmpty() || n.chars().anyMatch(Character::isISOControl)) {
            throw new PayeeRefused(422, "VALIDATION_FAILED", "name is required and may not contain control characters.");
        }
        return n;
    }

    @Override
    public void validate(Add c) {
        cleanName(c.name());
        if (c.name().strip().length() > limits.maxNameLength()) {
            throw new PayeeRefused(422, "VALIDATION_FAILED", "name is at most " + limits.maxNameLength() + " characters.");
        }
        boolean proxy = c.proxyType() != null && !c.proxyType().isBlank();
        boolean account = c.accountId() != null && !c.accountId().isBlank();
        if (proxy == account || (proxy && (c.proxyValue() == null || c.proxyValue().isBlank()))) {
            throw new PayeeRefused(422, "VALIDATION_FAILED", "send either accountId (with bankCode for another bank) or proxyType with proxyValue.");
        }
        if (proxy && (c.bankCode() != null && !c.bankCode().isBlank())) {
            throw new PayeeRefused(422, "VALIDATION_FAILED", "a proxy payee has no bankCode.");
        }
    }

    @Override
    public void validateRename(String newName) {
        cleanName(newName);
        if (newName.strip().length() > limits.maxNameLength()) {
            throw new PayeeRefused(422, "VALIDATION_FAILED", "name is at most " + limits.maxNameLength() + " characters.");
        }
    }

    @Override
    public Payee add(Add c, Spent spent) {
        validate(c);
        if (store.countPayees(c.tenantId(), c.partyId()) >= limits.maxPerCustomer()) {
            throw new PayeeRefused(409, "PAYEE_LIMIT_REACHED", "You can save at most " + limits.maxPerCustomer() + " payees.");
        }
        Instant now = clock.instant();
        Payee payee = new Payee(c.tenantId(), payeeIds.get(), c.partyId(), cleanName(c.name()), blankToNull(c.accountId()),
                blankToNull(c.bankCode()), blankToNull(c.proxyType()), blankToNull(c.proxyValue()), true, now, null);
        if (!store.insertPayee(payee, payee.targetKey())) {
            throw new PayeeRefused(409, "PAYEE_EXISTS", "This payee is already in your list.");
        }
        changed(payee, "ADDED", "customer.payee.added.v1", null, spent, c.correlationId(), now);
        return payee;
    }

    @Override
    public Payee rename(String tenantId, String partyId, String payeeId, String newName, Spent spent, String correlationId) {
        validateRename(newName);
        Payee current = own(tenantId, partyId, payeeId);
        String name = cleanName(newName);
        Instant now = clock.instant();
        store.renamePayee(tenantId, partyId, payeeId, name, now);
        Payee renamed = new Payee(tenantId, payeeId, partyId, name, current.accountId(), current.bankCode(), current.proxyType(),
                current.proxyValue(), current.thirdParty(), current.addedAt(), current.firstPaidAt());
        changed(renamed, "RENAMED", "customer.payee.renamed.v1", "from " + current.name().length() + " to " + name.length() + " characters",
                spent, correlationId, now);
        return renamed;
    }

    @Override
    public Payee delete(String tenantId, String partyId, String payeeId, Spent spent, String correlationId) {
        Payee current = own(tenantId, partyId, payeeId);
        Instant now = clock.instant();
        store.deletePayee(tenantId, partyId, payeeId);
        changed(current, "DELETED", "customer.payee.deleted.v1", null, spent, correlationId, now);
        return current;
    }

    @Override
    public Payee recordFirstPayment(String tenantId, String partyId, String payeeId, String correlationId) {
        Payee current = own(tenantId, partyId, payeeId);
        Instant now = clock.instant();
        if (!store.markPayeePaid(tenantId, partyId, payeeId, now)) {
            return current; // already recorded: the first time wins
        }
        Payee paid = new Payee(tenantId, payeeId, partyId, current.name(), current.accountId(), current.bankCode(), current.proxyType(),
                current.proxyValue(), current.thirdParty(), current.addedAt(), now);
        store.appendPayeeAudit(tenantId, auditIds.get(), payeeId, partyId, "FIRST_PAYMENT_RECORDED", null, null, null, partyId,
                correlationId, now);
        return paid;
    }

    private Payee own(String tenantId, String partyId, String payeeId) {
        // Another customer's payee and an unknown id answer the same, so ids cannot be probed.
        return store.payeeOfParty(tenantId, partyId, payeeId)
                .orElseThrow(() -> new NotFound("PAYEE_NOT_FOUND", "There is no such payee in your list."));
    }

    private void changed(Payee payee, String action, String eventType, String detail, Spent spent, String correlationId, Instant at) {
        store.appendPayeeAudit(payee.tenantId(), auditIds.get(), payee.payeeId(), payee.partyId(), action, detail,
                spent == null ? null : spent.authorisationRef(), spent == null ? null : spent.authMethod(), payee.partyId(),
                correlationId, at);
        // No account number, proxy value or name in the event: consumers read the payee from this service.
        Map<String, Object> data = new LinkedHashMap<>();
        data.put("payeeId", payee.payeeId());
        data.put("partyId", payee.partyId());
        data.put("action", action);
        data.put("occurredAt", at.toString());
        events.publish(payee.tenantId(), eventType, payee.payeeId(), correlationId, data);
    }

    private static String blankToNull(String v) {
        return v == null || v.isBlank() ? null : v.strip();
    }
}
