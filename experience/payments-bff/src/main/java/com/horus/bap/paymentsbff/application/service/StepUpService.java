package com.horus.bap.paymentsbff.application.service;

import com.horus.bap.paymentsbff.application.port.in.StepUps;
import com.horus.bap.paymentsbff.application.port.out.MoneyLocksGateway;
import com.horus.bap.paymentsbff.application.port.out.PaymentProcess;
import com.horus.bap.paymentsbff.domain.model.MoneyLock;
import com.horus.bap.paymentsbff.application.port.out.PaymentProcess.StoredCreditor;
import com.horus.bap.paymentsbff.domain.model.CreditorRef;
import com.horus.bap.paymentsbff.application.port.out.StepUpGateway;
import com.horus.bap.paymentsbff.application.port.out.StepUpGateway.Display;
import com.horus.bap.paymentsbff.application.port.out.StepUpGateway.Issued;
import com.horus.bap.paymentsbff.application.port.out.StepUpGateway.Refused;
import com.horus.bap.paymentsbff.application.port.out.StepUpGateway.Verified;
import com.horus.bap.paymentsbff.domain.model.PaymentStatus;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/**
 * Forwards to iam, which owns the challenge, the checks and the audit. For signing a payment order the BFF builds the
 * binding and the display from the stored order, never from what the app sent (dynamic linking, review M1 of #382).
 */
public class StepUpService implements StepUps {

    private final StepUpGateway iam;
    private final PaymentProcess process;
    private final String orderSignAction;
    private final List<String> payeeKeys;
    private final MoneyLocksGateway moneyLocks;
    private final String moneyLockUnlockAction;

    /**
     * @param orderSignAction the action whose binding is derived from the stored payment order
     * @param payeeKeys       binding keys, in order of preference, whose value is shown masked as the payee
     * @param moneyLockUnlockAction the action whose binding is derived from the customer's own stored Money Lock
     */
    public StepUpService(StepUpGateway iam, PaymentProcess process, String orderSignAction, List<String> payeeKeys,
                         MoneyLocksGateway moneyLocks, String moneyLockUnlockAction) {
        this.iam = iam;
        this.process = process;
        this.orderSignAction = orderSignAction;
        this.payeeKeys = List.copyOf(payeeKeys);
        this.moneyLocks = moneyLocks;
        this.moneyLockUnlockAction = moneyLockUnlockAction;
    }

    @Override
    public Issued challenge(String tenantId, String customerId, String idempotencyKey, String action, String method, Map<String, String> binding) {
        if (orderSignAction.equals(action)) {
            PaymentStatus order = order(tenantId, customerId, binding.get("paymentId"));
            Map<String, String> facts = new LinkedHashMap<>();
            facts.put("paymentId", order.paymentId());
            facts.put("debtorAccountId", order.fromAccountId());
            Binding creditor = creditorBinding(tenantId, customerId, order, binding.get("caseVersion"));
            facts.put("creditorRef", creditor.ref());
            facts.put("currency", order.amount().currency().getCurrencyCode());
            facts.put("amountMinor", Long.toString(order.amount().minorUnits()));
            Display display = new Display(order.amount().currency().getCurrencyCode(), order.amount().minorUnits(), creditor.payee());
            return iam.challenge(tenantId, customerId, idempotencyKey, action, method, facts, display);
        }
        if (moneyLockUnlockAction.equals(action)) {
            // The facts the customer approves come from the lock payments holds for them, never from the app: what payments checks at
            // unlock is the same four values. A lock that is not theirs is the same 404 as an unknown one.
            MoneyLock lock = moneyLocks.list(tenantId, customerId).stream().filter(l -> l.lockId().equals(binding.get("lockId"))).findFirst()
                    .orElseThrow(() -> new Refused(404, "MONEY_LOCK_NOT_FOUND", "There is no such Money Lock for you."));
            Map<String, String> facts = new LinkedHashMap<>();
            facts.put("lockId", lock.lockId());
            facts.put("accountId", lock.accountId());
            facts.put("currency", lock.amount().currency().getCurrencyCode());
            facts.put("amountMinor", Long.toString(lock.amount().minorUnits()));
            return iam.challenge(tenantId, customerId, idempotencyKey, action, method, facts,
                    new Display(lock.amount().currency().getCurrencyCode(), lock.amount().minorUnits(), null));
        }
        String payee = payeeKeys.stream().map(binding::get).filter(v -> v != null && !v.isBlank()).findFirst().map(StepUpService::mask).orElse(null);
        return iam.challenge(tenantId, customerId, idempotencyKey, action, method, binding, new Display(null, null, payee));
    }

    @Override
    public Verified verify(String tenantId, String customerId, String idempotencyKey, String challengeId, String proof) {
        return iam.verify(tenantId, customerId, idempotencyKey, challengeId, proof);
    }

    /** The reference iam binds the token to, and what the sheet shows as the payee. The reference of a beneficiary abroad is never shown. */
    private record Binding(String ref, String payee) {
    }

    /**
     * The reference payments rebuilds from its stored order. For an account at this bank it is the account id; for another
     * bank {@code bankCode:accountNumber}. The case read shows the other bank's number masked, so the stored creditor is read
     * from payment-process (never from the app).
     *
     * <p>For a beneficiary abroad (M6) the stored creditor carries the keyed reference (ADR-0014) and the masked view in one read: the view
     * the customer confirmed and the reference bound are one snapshot. The app sends the {@code caseVersion} of the view it showed; if it
     * differs from this read the answer is 409 CASE_CHANGED and nothing reaches iam. A read without the reference is 503, never a fall back
     * to an account.
     */
    private Binding creditorBinding(String tenantId, String customerId, PaymentStatus order, String appCaseVersion) {
        // A payment abroad is checked first: even if the process ever returned an account id for it, the caseVersion check still runs.
        if (!PaymentStatus.isOverseas(order.type()) && order.toAccountId() != null) {
            return new Binding(order.toAccountId(), mask(order.toAccountId()));
        }
        StoredCreditor c = process.findCreditor(tenantId, customerId, order.paymentId())
                .orElseThrow(() -> new Refused(404, "PAYMENT_NOT_FOUND", "No payment " + order.paymentId() + " for you."));
        if (PaymentStatus.isOverseas(order.type())) {
            if (appCaseVersion == null || appCaseVersion.isBlank()) {
                throw new Refused(422, "VALIDATION_FAILED", "binding.caseVersion is required to sign a payment abroad.");
            }
            if (c.creditorRef() == null || c.creditorRef().isBlank() || c.overseas() == null) {
                throw new Refused(503, "SERVICE_UNAVAILABLE", "Payments are not available right now. Nothing was sent; try again shortly.");
            }
            if (!c.overseas().caseVersion(order.paymentId(), order.type(), order.amount()).equals(appCaseVersion)) {
                throw new Refused(409, "CASE_CHANGED", "This payment changed since you looked at it. Open it again to check the details.");
            }
            return new Binding(c.creditorRef(), c.overseas().payeeLine());
        }
        // A bill is bound to its biller code, which is what payments rebuilds from the stored order (SignBinding, kind BILLER) (#317).
        if (c.billerCode() != null && !c.billerCode().isBlank()) {
            return new Binding(c.billerCode(), c.billerCode());
        }
        // A PayNow or QR payment is bound to its name check: payments rebuilds the same reference from the stored order.
        String ref = c.proxyLookupId() != null ? c.proxyLookupId() : CreditorRef.of(c.accountNumber(), c.bankCode());
        return new Binding(ref, mask(ref));
    }

    private PaymentStatus order(String tenantId, String customerId, String paymentId) {
        if (paymentId == null || paymentId.isBlank()) {
            throw new Refused(422, "VALIDATION_FAILED", "binding.paymentId is required to sign a payment order.");
        }
        PaymentStatus order = process.find(tenantId, customerId, paymentId)
                .orElseThrow(() -> new Refused(404, "PAYMENT_NOT_FOUND", "No payment " + paymentId + " for you."));
        if (order.terminal()) {
            throw new Refused(409, "PAYMENT_NOT_PENDING", "This payment is already " + order.status() + ".");
        }
        return order;
    }

    /** "DBSSSGSG:0123456789" becomes "DBSSSGSG ****6789"; "+6591234567" becomes "****4567". */
    static String mask(String ref) {
        int colon = ref.lastIndexOf(':');
        String prefix = colon > 0 ? ref.substring(0, colon) + " " : "";
        String tail = colon > 0 ? ref.substring(colon + 1) : ref;
        String last = tail.length() <= 4 ? "" : tail.substring(tail.length() - 4);
        String masked = prefix + "****" + last;
        return masked.length() > 140 ? masked.substring(masked.length() - 140) : masked;
    }
}
