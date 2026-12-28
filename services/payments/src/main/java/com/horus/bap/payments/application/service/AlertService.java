package com.horus.bap.payments.application.service;

import com.horus.bap.commons.money.Money;
import com.horus.bap.payments.application.port.in.AlertUseCase;
import com.horus.bap.payments.application.port.out.AlertStore;
import com.horus.bap.payments.application.port.out.M4Events;
import com.horus.bap.payments.config.M4Properties;
import com.horus.bap.payments.domain.model.HolderNameMask;
import com.horus.bap.payments.domain.model.MoneyLock;
import com.horus.bap.payments.domain.model.PaymentAlert;
import com.horus.bap.payments.domain.model.PaymentAlert.Kind;
import com.horus.bap.payments.domain.model.v2.PaymentOrderV2;
import com.horus.bap.payments.domain.model.v2.StandingInstruction;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.time.Instant;
import java.time.LocalDate;
import java.time.format.DateTimeFormatter;
import java.util.HexFormat;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * The customer's alerts (#320, #321). An alert is raised once per kind and source, in the transaction of the event that caused it,
 * with the outbox event from which `payment-process` sends a message with a general text (D-163). Wording comes from {@link M4Properties.Alerts}; the payer is
 * masked here again whatever the hub sent, and the payer's note never reaches an alert (D-115). An alert about a payment names its payee
 * from {@link MaskedPayees}, never from the caller.
 */
public class AlertService implements AlertUseCase {

    private static final DateTimeFormatter DAY = DateTimeFormatter.ofPattern("d MMM yyyy", Locale.ENGLISH);
    private static final Pattern PLACEHOLDER = Pattern.compile("\\{(\\w+)}");

    private final AlertStore store;
    private final M4Events events;
    private final M4Properties.Alerts props;
    private final MaskedPayees payees;

    public AlertService(AlertStore store, M4Events events, M4Properties.Alerts props, MaskedPayees payees) {
        this.store = store;
        this.events = events;
        this.props = props;
        this.payees = payees;
    }

    /** Money arrived on an account. Call inside a transaction. @return false when this credit was already alerted */
    public boolean creditReceived(String tenantId, String partyId, String accountId, Money amount, String hubReference, String entryReference,
                                  String payerMasked, Instant at, String correlationId) {
        String payer = payerMasked == null || payerMasked.isBlank() ? null : HolderNameMask.mask(payerMasked);
        String body = shown(amount) + (payer == null ? " arrived." : " arrived from " + payer + ".");
        return raise(new PaymentAlert(tenantId, id(tenantId, Kind.CREDIT_RECEIVED, hubReference), partyId, Kind.CREDIT_RECEIVED,
                hubReference, null, accountId, amount, payer, null, entryReference(entryReference), props.creditTitle(), body, at, null), correlationId);
    }

    /** A settled payment came back. Call inside a transaction. @return false when this return was already alerted */
    public boolean paymentReturned(String tenantId, String partyId, String paymentId, String accountId, Money amount,
                                   String reasonCode, boolean recalled, String returnReference, Instant at, String correlationId) {
        String why = recalled ? props.recalledText() : props.returnWording().getOrDefault(reasonCode == null ? "" : reasonCode,
                props.defaultReturnText());
        String body = shown(amount) + " is back in your account. " + why;
        String code = recalled ? "RECALLED" : reasonCode;
        return raise(new PaymentAlert(tenantId, id(tenantId, Kind.PAYMENT_RETURNED, paymentId), partyId, Kind.PAYMENT_RETURNED, paymentId,
                paymentId, accountId, amount, payees.of(tenantId, paymentId), code, entryReference(returnReference),
                props.returnTitle(), body, at, null), correlationId);
    }

    /**
     * A customer asked for a payment back (D-139). Raised in the transaction of the request, once per case; it cannot be switched off.
     * Call inside a transaction.
     */
    public boolean recallRequested(String tenantId, String partyId, String recallId, String paymentId, String accountId, Money amount,
                                   String entryReference, Instant at, String correlationId) {
        String body = shown(amount) + ". " + props.recallRequestedText();
        return raise(new PaymentAlert(tenantId, id(tenantId, Kind.RECALL_REQUESTED, recallId), partyId, Kind.RECALL_REQUESTED, recallId,
                paymentId, accountId, amount, payees.of(tenantId, paymentId), "RECALL_REQUESTED",
                entryReference(entryReference), props.recallRequestedTitle(), body, at, null), correlationId);
    }

    /** What a four-eyes repair decided about a payment whose outcome was unknown (#328). Once per case; call inside the transaction of the approval. */
    public boolean repairResolved(String tenantId, String partyId, String caseId, String paymentId, String accountId, Money amount,
                                  RepairOutcome outcome, Instant at, String correlationId) {
        String why = switch (outcome) {
            case SETTLED -> props.repairSettledText();
            case FAILED -> props.repairFailedText();
            case RELEASED -> props.repairReleasedText();
        };
        String body = shown(amount) + ". " + why;
        return raise(new PaymentAlert(tenantId, id(tenantId, Kind.REPAIR_RESOLVED, caseId), partyId, Kind.REPAIR_RESOLVED, caseId, paymentId,
                accountId, amount, payees.of(tenantId, paymentId), outcome.name(), null, props.repairTitle(), body, at,
                null), correlationId);
    }

    /**
     * The hub advised a collection under a direct debit (#313, #314), accepted or refused. Once per debit; call inside the transaction
     * that stores the advice. The biller's name is not on the advice, so the alert says "a direct debit" and the amount.
     */
    public boolean mandateDebit(String tenantId, String partyId, String debitId, String mandateId, Money amount, boolean accepted,
                                String reasonCode, Instant at, String correlationId) {
        String body = shown(amount) + " " + (accepted ? props.debitTakenText() : props.debitRefusedText());
        return raise(new PaymentAlert(tenantId, id(tenantId, Kind.MANDATE_DEBIT, debitId), partyId, Kind.MANDATE_DEBIT, debitId, null, null,
                amount, null, accepted ? "ACCEPTED" : (reasonCode == null ? "REFUSED" : reasonCode), null,
                accepted ? props.debitTakenTitle() : props.debitRefusedTitle(), body, at, null), correlationId);
    }

    /** A direct debit was ended by the organisation, the bank or a lapse, not by the customer. Once per mandate; call inside a transaction. */
    public boolean mandateEnded(String tenantId, String partyId, String mandateId, String accountId, String billerName, String endedBy,
                                Instant at, String correlationId) {
        String body = (billerName == null || billerName.isBlank() ? "" : billerName + ". ") + props.mandateEndedText();
        return raise(new PaymentAlert(tenantId, id(tenantId, Kind.MANDATE_ENDED, mandateId), partyId, Kind.MANDATE_ENDED, mandateId, null,
                accountId, null, null, endedBy, null, props.mandateEndedTitle(), body, at, null), correlationId);
    }

    /** What is left of a plan after a payment that was not made. */
    enum PlanAfter { GOES_ON, NONE_LEFT, NOT_SET_UP }

    /**
     * A payment of a repeating plan was not made: {@code failed} is null when it never started, else the payment that did not go
     * through, told with its own amount: the plan may have another one by now.
     * Once per plan and occurrence; call inside a transaction. The amount and payee of a payment that never started are in the words only,
     * so no client shows them as money that moved. It names no reason: the payment's own screen says what may be said.
     */
    boolean planPaymentNotMade(StandingInstruction plan, int occurrence, LocalDate dueOn, PaymentOrderV2 failed, String payeeMasked,
                                      PlanAfter after, Instant at, String correlationId) {
        boolean made = failed != null;
        Kind kind = made ? Kind.PLAN_PAYMENT_FAILED : Kind.PLAN_PAYMENT_MISSED;
        Money amount = made ? failed.amount() : plan.amount();
        String payment = shown(amount) + (payeeMasked == null ? "" : " to " + payeeMasked);
        String body = fill(after == PlanAfter.NOT_SET_UP ? props.planNotSetUpText() : props.planPaymentText(),
                Map.of("payment", payment, "date", DAY.format(dueOn))) + (after == PlanAfter.NONE_LEFT ? " " + props.planLastText() : "");
        String source = plan.instructionId() + ":" + occurrence;
        return raise(new PaymentAlert(plan.tenantId(), id(plan.tenantId(), kind, source), plan.partyId(), kind, source,
                made ? failed.paymentId() : null, plan.debtorAccountId(), made ? amount : null, made ? payeeMasked : null, null, null,
                made ? props.planFailedTitle() : props.planMissedTitle(), body, at, null), correlationId);
    }

    /**
     * A higher daily limit the customer asked for has started. Once per raise, told by the time it was due; call inside a transaction. The
     * figure is in the words only: an alert's amount is money, and none moved.
     */
    public boolean limitRaised(String tenantId, String partyId, String limitType, Money daily, Instant dueAt, Instant at, String correlationId) {
        String name = props.limitNames().getOrDefault(limitType, props.limitNameOther());
        String body = fill(props.limitRaisedText(), Map.of("limit", name, "amount", shown(daily)));
        String source = partyId + ":" + limitType + ":" + dueAt;
        return raise(new PaymentAlert(tenantId, id(tenantId, Kind.LIMIT_RAISED, source), partyId, Kind.LIMIT_RAISED, source, null, null, null,
                null, null, null, props.limitRaisedTitle(), body, at, null), correlationId);
    }

    /** Locked money is free again, after the wait or because the core ended the lock (D-102). Once per lock; call inside a transaction. */
    public boolean moneyLockReleased(MoneyLock lock, Instant at, String correlationId) {
        String body = fill(props.lockReleasedText(), Map.of("amount", shown(lock.amount())));
        return raise(new PaymentAlert(lock.tenantId(), id(lock.tenantId(), Kind.MONEY_LOCK_RELEASED, lock.lockId()), lock.partyId(),
                Kind.MONEY_LOCK_RELEASED, lock.lockId(), null, lock.accountId(), lock.amount(), null, null, null,
                props.lockReleasedTitle(), body, at, null), correlationId);
    }

    /** The customer asked for a higher daily limit, which starts after a wait. Once per request; call inside a transaction. */
    public boolean limitRaiseRequested(String tenantId, String partyId, String limitType, Money daily, Instant requestedAt, String correlationId) {
        String name = props.limitNames().getOrDefault(limitType, props.limitNameOther());
        return notice(tenantId, partyId, Kind.LIMIT_RAISE_REQUESTED, partyId + ":" + limitType + ":" + requestedAt, null, null,
                props.limitRequestedTitle(), fill(props.limitRequestedText(), Map.of("limit", name, "amount", shown(daily))), requestedAt,
                correlationId);
    }

    /** The customer asked to unlock a Money Lock, which happens after a wait. Once per request; call inside a transaction. */
    public boolean unlockRequested(MoneyLock lock, String correlationId) {
        return notice(lock.tenantId(), lock.partyId(), Kind.MONEY_LOCK_UNLOCK_REQUESTED, lock.lockId() + ":" + lock.unlockRequestedAt(), null,
                lock.accountId(), props.unlockRequestedTitle(), fill(props.unlockRequestedText(), Map.of("amount", shown(lock.amount()))),
                lock.unlockRequestedAt(), correlationId);
    }

    /**
     * A payment asked back will not come back, whether our operator or the receiving bank said so. Once per case; call inside the transaction
     * of the answer. It gives no reason and does not say who refused.
     */
    public boolean recallRefused(String tenantId, String partyId, String recallId, String paymentId, String accountId, Money amount, Instant at,
                                 String correlationId) {
        String payee = payees.of(tenantId, paymentId);
        String payment = shown(amount) + (payee == null ? "" : " to " + payee);
        return notice(tenantId, partyId, Kind.RECALL_REFUSED, recallId, paymentId, accountId, props.recallRefusedTitle(),
                fill(props.recallRefusedText(), Map.of("payment", payment)), at, correlationId);
    }

    /** An organisation asks for a new direct debit, which lapses after {@code lastDay}. Once per mandate; call inside a transaction. */
    public boolean mandateRequested(String tenantId, String partyId, String mandateId, String accountId, String billerName, LocalDate lastDay,
                                    Instant at, String correlationId) {
        String organisation = billerName == null || billerName.isBlank() ? props.mandateOrganisationOther() : billerName;
        return notice(tenantId, partyId, Kind.MANDATE_REQUESTED, mandateId, null, accountId, props.mandateRequestedTitle(),
                fill(props.mandateRequestedText(), Map.of("organisation", organisation, "date", DAY.format(lastDay))), at, correlationId);
    }

    /** A repeating plan was stopped on request (D-122). Once per plan; call inside a transaction. */
    public boolean planStopped(StandingInstruction plan, String payeeMasked, Instant at, String correlationId) {
        return notice(plan.tenantId(), plan.partyId(), Kind.PLAN_STOPPED, plan.instructionId(), null, plan.debtorAccountId(), props.planStoppedTitle(),
                fill(props.planStoppedText(), Map.of("payment", payment(plan.amount(), payeeMasked))), at, correlationId);
    }

    /** One payment of a plan was skipped on request (D-122). Once per plan and occurrence; call inside a transaction. */
    public boolean planPaymentSkipped(StandingInstruction plan, int occurrence, LocalDate dueOn, String payeeMasked, Instant at, String correlationId) {
        String text = plan.status() == StandingInstruction.Status.COMPLETED ? props.planSkippedLastText() : props.planSkippedText();
        return notice(plan.tenantId(), plan.partyId(), Kind.PLAN_PAYMENT_SKIPPED, plan.instructionId() + ":" + occurrence, null,
                plan.debtorAccountId(), props.planSkippedTitle(), fill(text, Map.of("payment", payment(plan.amount(), payeeMasked), "date",
                        DAY.format(dueOn))), at, correlationId);
    }

    /** A scheduled payment was cancelled on request before its day (D-122). Once per payment; call inside a transaction. */
    public boolean scheduledPaymentCancelled(PaymentOrderV2 order, Instant at, String correlationId) {
        return notice(order.tenantId(), order.partyId(), Kind.SCHEDULED_PAYMENT_CANCELLED, order.paymentId(), order.paymentId(),
                order.debtorAccountId(), props.scheduledCancelledTitle(), fill(props.scheduledCancelledText(), Map.of("payment",
                        payment(order.amount(), payees.of(order.tenantId(), order.paymentId())), "date", DAY.format(order.requestedExecutionDate()))), at,
                correlationId);
    }

    /** A plan ended because nobody confirmed its first payment. Once per plan; call inside a transaction. */
    boolean planNotSetUp(StandingInstruction plan, PaymentOrderV2 first, String payeeMasked, Instant at, String correlationId) {
        return notice(plan.tenantId(), plan.partyId(), Kind.PLAN_NOT_SET_UP, plan.instructionId(), first.paymentId(), plan.debtorAccountId(),
                props.planNotConfirmedTitle(), fill(props.planNotConfirmedText(), Map.of("payment", payment(first.amount(), payeeMasked))), at,
                correlationId);
    }

    private String payment(Money amount, String payeeMasked) {
        return shown(amount) + (payeeMasked == null ? "" : " to " + payeeMasked);
    }

    /** An alert with words only: no money moved, so it has no amount a client could show as money. */
    private boolean notice(String tenantId, String partyId, Kind kind, String source, String paymentId, String accountId, String title, String body,
                           Instant at, String correlationId) {
        return raise(new PaymentAlert(tenantId, id(tenantId, kind, source), partyId, kind, source, paymentId, accountId, null, null, null, null,
                title, body, at, null), correlationId);
    }

    /** How a repair ended for the customer. */
    public enum RepairOutcome { SETTLED, FAILED, RELEASED }

    private static String entryReference(String reference) {
        return reference == null || reference.isBlank() ? null : reference;
    }

    private boolean raise(PaymentAlert a, String correlationId) {
        if (!store.insert(a)) {
            return false;
        }
        events.alertRaised(a, correlationId);
        return true;
    }

    @Override
    public Page list(String tenantId, String partyId, String cursor, int limit) {
        int n = Math.max(1, Math.min(limit, 100));
        List<PaymentAlert> rows = store.page(tenantId, partyId, cursor, n);
        boolean more = rows.size() > n;
        List<PaymentAlert> data = more ? rows.subList(0, n) : rows;
        PaymentAlert last = data.isEmpty() ? null : data.get(data.size() - 1);
        return new Page(data, more && last != null ? last.createdAt() + "|" + last.alertId() : null);
    }

    /** The amount as the app writes it, such as S$1,250.00. */
    private String shown(Money m) {
        String code = m.currency().getCurrencyCode();
        String sign = props.currencySigns().get(code);
        return (sign == null ? code + " " : sign) + format(m);
    }

    /** Each {@code {name}} once, in one pass, so a value that looks like a placeholder stays as it is. */
    private static String fill(String text, Map<String, String> values) {
        return PLACEHOLDER.matcher(text).replaceAll(m -> Matcher.quoteReplacement(values.getOrDefault(m.group(1), m.group())));
    }

    private static String format(Money m) {
        long minor = m.minorUnits();
        int digits = m.currency().getDefaultFractionDigits();
        if (digits <= 0) {
            return String.format("%,d", minor);
        }
        long unit = (long) Math.pow(10, digits);
        return String.format("%,d.%0" + digits + "d", minor / unit, Math.abs(minor % unit));
    }

    private static String id(String tenantId, Kind kind, String source) {
        try {
            MessageDigest md = MessageDigest.getInstance("SHA-256");
            String h = HexFormat.of().formatHex(md.digest((tenantId + "|" + kind + "|" + source).getBytes(StandardCharsets.UTF_8)));
            return "alt_" + h.substring(0, 32);
        } catch (java.security.NoSuchAlgorithmException e) {
            throw new IllegalStateException(e);
        }
    }
}
