package com.horus.bap.paymentprocess.application.service;

import com.horus.bap.paymentprocess.application.port.in.PaymentUseCase;
import com.horus.bap.paymentprocess.application.port.in.PaymentUseCase.StartPayment;
import com.horus.bap.paymentprocess.application.port.out.OccurrenceStarts;
import com.horus.bap.paymentprocess.application.port.out.StandingInstructions;
import com.horus.bap.paymentprocess.application.port.out.StandingInstructions.Instruction;
import com.horus.bap.paymentprocess.application.port.out.StandingInstructions.LastDue;
import com.horus.bap.paymentprocess.domain.model.ExternalCreditor;
import com.horus.bap.paymentprocess.domain.model.PaymentCase;
import com.horus.bap.paymentprocess.domain.model.ScheduleSpec;
import java.time.Duration;
import java.util.Map;
import java.util.Objects;
import java.util.Set;
import java.util.function.Consumer;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.ObjectMapper;

/**
 * Starts the payment of an occurrence when payments says its day came ({@code payments.standing-instruction.occurrence-due.v1}, #312).
 * The occurrence is an ordinary payment case: it runs the same process as any payment, so limits, eligibility, screening and the rest are
 * checked again on its day, with today's rules and today's figures. This class decides nothing about the payment; it only builds the
 * request from the instruction.
 */
public class OccurrenceStarter {

    public static final String OCCURRENCE_DUE = "payments.standing-instruction.occurrence-due.v1";

    /** The payment id stored for an occurrence that will never be paid, so it is not taken over again. */
    static final String NOT_PAID = "-";

    private static final Logger LOG = LoggerFactory.getLogger(OccurrenceStarter.class);

    public enum Result {
        IGNORED,
        STARTED,
        DUPLICATE,
        SKIPPED
    }

    /** Stores the case and starts its process in one transaction, so a start that fails leaves nothing behind. */
    @FunctionalInterface
    public interface Launch {
        PaymentCase start(StartPayment command);
    }

    private final StandingInstructions instructions;
    private final OccurrenceStarts starts;
    private final PaymentUseCase payments;
    private final Launch launch;
    private final Consumer<String> missed;
    private final ObjectMapper json;
    private final String limitChannel;
    private final Duration lease;

    /**
     * @param limitChannel the channel of the bank's caps that applies to a payment no customer is making, MOBILE, WEB or empty (the strictest)
     * @param missed       told the reason of every payment that will not be made, so staff see it as a figure
     */
    public OccurrenceStarter(StandingInstructions instructions, OccurrenceStarts starts, PaymentUseCase payments, Launch launch,
                             ObjectMapper json, String limitChannel, Duration lease, Consumer<String> missed) {
        this.instructions = Objects.requireNonNull(instructions);
        this.starts = Objects.requireNonNull(starts);
        this.payments = Objects.requireNonNull(payments);
        this.launch = Objects.requireNonNull(launch);
        this.missed = Objects.requireNonNull(missed);
        this.json = Objects.requireNonNull(json);
        this.lease = Objects.requireNonNull(lease);
        this.limitChannel = limitChannel == null || limitChannel.isBlank() ? null : limitChannel;
    }

    /** @throws RuntimeException when the start failed and the event should be delivered again */
    public Result handleMessage(String payload) {
        if (payload == null || payload.isBlank()) {
            return Result.IGNORED;
        }
        JsonNode event;
        try {
            event = json.readTree(payload);
        } catch (RuntimeException e) {
            LOG.warn("dropping malformed standing instruction event: {}", e.toString());
            return Result.IGNORED;
        }
        if (!OCCURRENCE_DUE.equals(event.path("type").asString(""))) {
            return Result.IGNORED;
        }
        String tenant = event.path("tenantid").asString("");
        JsonNode data = event.path("data");
        String id = data.path("instructionId").asString("");
        String party = data.path("partyId").asString("");
        int occurrence = data.path("occurrence").asInt(0);
        if (tenant.isBlank() || id.isBlank() || party.isBlank() || occurrence < 1) {
            LOG.warn("dropping occurrence-due event id={} because tenant, instruction, party or occurrence is missing", event.path("id").asString(""));
            return Result.IGNORED;
        }
        return start(tenant, id, party, occurrence);
    }

    /**
     * Takes over the claims whose start died (no payment after the lease) and starts them again. A start that still fails stays claimed
     * and is tried at the next sweep; it never disappears silently.
     *
     * @return how many occurrences were started or reported
     */
    public int recover(int limit) {
        int done = 0;
        for (OccurrenceStarts.Claim c : starts.stale(lease, limit)) {
            try {
                Result r = start(c.tenantId(), c.instructionId(), c.partyId(), c.occurrence());
                if (r == Result.STARTED || r == Result.SKIPPED) {
                    done++;
                }
            } catch (RuntimeException e) {
                LOG.warn("occurrence {} of {} could not be recovered, it will be tried again: {}", c.occurrence(), c.instructionId(), e.toString());
            }
        }
        return done;
    }

    private Result start(String tenant, String id, String party, int occurrence) {
        if (!starts.claim(tenant, id, party, occurrence, lease)) {
            return Result.DUPLICATE;
        }
        try {
            // A start that died after the case was stored left the case behind: it runs, so there is nothing to start or to report.
            PaymentCase already = existing(tenant, party, id, occurrence);
            if (already != null && already.instanceId() != null) {
                starts.started(tenant, id, occurrence, already.paymentId());
                return Result.STARTED;
            }
            Instruction i = instructions.find(tenant, id, party).orElse(null);
            if (i == null) {
                starts.started(tenant, id, occurrence, NOT_PAID);
                LOG.warn("occurrence {} of {} not started: payments knows no such plan of this customer", occurrence, id);
                return Result.SKIPPED;
            }
            if (!i.runnable() || !party.equals(i.partyId())) {
                // The plan was stopped between the announcement and the start: the customer is told this occurrence will not run.
                return notPaid(tenant, id, party, occurrence, "PLAN_STOPPED");
            }
            LastDue last = i.lastDue();
            if (last == null || last.occurrence() < occurrence) {
                // Payments has not said which date this payment has (an older version, or a plan skipped a moment ago): ask again later.
                throw new IllegalStateException("payments names no date for this payment yet");
            }
            if (last.occurrence() > occurrence) {
                return notPaid(tenant, id, party, occurrence, "NEXT_OCCURRENCE_DUE"); // payments takes an order for the last one only
            }
            if (!last.payable()) {
                return notPaid(tenant, id, party, occurrence, "START_PAST_CATCH_UP");
            }
            if (Boolean.TRUE.equals(last.approvalMissing())) {
                return notPaid(tenant, id, party, occurrence, "APPROVAL_MISSING"); // nobody is there to confirm it on the day (D-122)
            }
            StartPayment start = startOf(tenant, i, last);
            if (start == null) {
                return notPaid(tenant, id, party, occurrence, "CREDITOR_KIND_NOT_REPEATABLE");
            }
            if (start.billerCode() != null && start.billReference() == null) {
                String ref = instructions.billReference(tenant, id, party).orElse(null);
                if (ref == null) {
                    return notPaid(tenant, id, party, occurrence, "PLAN_STOPPED");
                }
                start = withReference(start, ref);
            }
            String paymentId;
            try {
                paymentId = launch.start(start).paymentId();
            } catch (PaymentFailure refused) {
                // The bank would refuse the same request from the customer (the account closed, the type switched off): trying again changes nothing.
                return notPaid(tenant, id, party, occurrence, refused.code());
            }
            starts.started(tenant, id, occurrence, paymentId);
            return Result.STARTED;
        } catch (RuntimeException e) {
            // The claim stays: a redelivery inside the lease is ignored, and the sweep takes the occurrence over once the lease ran out.
            LOG.warn("occurrence {} of {} did not start, the sweep will try again: {}", occurrence, id, e.toString());
            throw e;
        }
    }

    private PaymentCase existing(String tenant, String party, String id, int occurrence) {
        try {
            return payments.get(tenant, party, PaymentService.occurrenceId(tenant, id, occurrence));
        } catch (CaseNotFound none) {
            return null;
        }
    }

    /** Reported first and marked after, so a report that did not reach payments is made again. Repeating it changes nothing there. */
    private Result notPaid(String tenant, String id, String party, int occurrence, String reason) {
        instructions.reportMissed(tenant, id, party, occurrence, reason);
        starts.started(tenant, id, occurrence, NOT_PAID);
        missed.accept(reason);
        LOG.error("occurrence {} of {} will not be paid: {}; reported to payments as missed", occurrence, id, reason);
        return Result.SKIPPED;
    }

    private static StartPayment withReference(StartPayment s, String reference) {
        return new StartPayment(s.tenantId(), s.customerId(), s.paymentType(), s.debtorAccountId(), s.creditorAccountId(),
                s.creditorAccount(), s.amount(), s.remittanceInformation(), s.endToEndId(), s.payeeId(), s.proxyLookupId(), s.qrPayload(),
                s.channel(), s.deviceId(), s.billerCode(), reference, s.schedule());
    }

    private StartPayment startOf(String tenant, Instruction i, LastDue due) {
        Map<String, Object> c = i.creditor();
        String kind = String.valueOf(c.get("kind"));
        ScheduleSpec schedule = new ScheduleSpec(due.executionDate(), null, null, null, null, null, i.instructionId(), due.occurrence());
        return switch (kind) {
            case "ACCOUNT" -> {
                String bank = text(c, "bankCode");
                if (bank == null) {
                    yield new StartPayment(tenant, i.partyId(), i.paymentType(), i.debtorAccountId(), text(c, "accountNumber"), null, i.amount(),
                            i.remittance(), null, null, null, null, limitChannel, null, null, null, schedule);
                }
                yield new StartPayment(tenant, i.partyId(), i.paymentType(), i.debtorAccountId(), null,
                        ExternalCreditor.of(text(c, "accountNumber"), bank, text(c, "name")), i.amount(), i.remittance(), null, null, null,
                        null, limitChannel, null, null, null, schedule);
            }
            case "BILLER" -> new StartPayment(tenant, i.partyId(), i.paymentType(), i.debtorAccountId(), null, null, i.amount(),
                    i.remittance(), null, null, null, null, limitChannel, null, text(c, "billerCode"), null, schedule);
            default -> null;
        };
    }

    private static String text(Map<String, Object> m, String key) {
        Object v = m.get(key);
        return v == null || v.toString().isBlank() ? null : v.toString();
    }

    /** Kinds of creditor an occurrence can be paid to. A proxy is not among them: its name check expires. */
    public static Set<String> repeatableKinds() {
        return Set.of("ACCOUNT", "BILLER");
    }
}
