package com.horus.bap.paymentprocess.application.service;

import com.horus.bap.paymentprocess.application.port.in.PaymentUseCase;
import com.horus.bap.paymentprocess.application.port.in.PaymentUseCase.StartPayment;
import com.horus.bap.paymentprocess.application.port.out.OccurrenceStarts;
import com.horus.bap.paymentprocess.application.port.out.StandingInstructions;
import com.horus.bap.paymentprocess.application.port.out.StandingInstructions.Instruction;
import com.horus.bap.paymentprocess.domain.model.ExternalCreditor;
import com.horus.bap.paymentprocess.domain.model.ScheduleSpec;
import java.time.Duration;
import java.util.Map;
import java.util.Objects;
import java.util.Set;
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

    private final StandingInstructions instructions;
    private final OccurrenceStarts starts;
    private final PaymentUseCase payments;
    private final ObjectMapper json;
    private final String limitChannel;
    private final Duration lease;

    /** @param limitChannel the channel of the bank's caps that applies to a payment no customer is making, MOBILE, WEB or empty (the strictest) */
    public OccurrenceStarter(StandingInstructions instructions, OccurrenceStarts starts, PaymentUseCase payments, ObjectMapper json,
                             String limitChannel, Duration lease) {
        this.instructions = Objects.requireNonNull(instructions);
        this.starts = Objects.requireNonNull(starts);
        this.payments = Objects.requireNonNull(payments);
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
            Instruction i = instructions.find(tenant, id, party).orElse(null);
            if (i == null || !i.runnable() || !party.equals(i.partyId())) {
                // The plan was stopped (or is gone) between the announcement and the start: the customer is told this occurrence will not run.
                starts.started(tenant, id, occurrence, NOT_PAID);
                if (i != null) {
                    instructions.reportMissed(tenant, id, party, occurrence, "PLAN_STOPPED");
                }
                LOG.info("occurrence {} of {} not started: the instruction is gone or stopped", occurrence, id);
                return Result.SKIPPED;
            }
            StartPayment start = startOf(tenant, i, occurrence);
            if (start == null) {
                starts.started(tenant, id, occurrence, NOT_PAID);
                instructions.reportMissed(tenant, id, party, occurrence, "CREDITOR_KIND_NOT_REPEATABLE");
                LOG.warn("occurrence {} of {} not started: creditor kind {} cannot repeat", occurrence, id, i.creditor().get("kind"));
                return Result.SKIPPED;
            }
            if (start.billerCode() != null && start.billReference() == null) {
                String ref = instructions.billReference(tenant, id, party).orElse(null);
                if (ref == null) {
                    starts.started(tenant, id, occurrence, NOT_PAID);
                    instructions.reportMissed(tenant, id, party, occurrence, "PLAN_STOPPED");
                    return Result.SKIPPED;
                }
                start = withReference(start, ref);
            }
            String paymentId = payments.start(start).paymentId();
            starts.started(tenant, id, occurrence, paymentId);
            return Result.STARTED;
        } catch (RuntimeException e) {
            // The claim stays: a redelivery inside the lease is ignored, and the sweep takes the occurrence over once the lease ran out.
            LOG.warn("occurrence {} of {} did not start, the sweep will try again: {}", occurrence, id, e.toString());
            throw e;
        }
    }

    private static StartPayment withReference(StartPayment s, String reference) {
        return new StartPayment(s.tenantId(), s.customerId(), s.paymentType(), s.debtorAccountId(), s.creditorAccountId(),
                s.creditorAccount(), s.amount(), s.remittanceInformation(), s.endToEndId(), s.payeeId(), s.proxyLookupId(), s.qrPayload(),
                s.channel(), s.deviceId(), s.billerCode(), reference, s.schedule());
    }

    private StartPayment startOf(String tenant, Instruction i, int occurrence) {
        Map<String, Object> c = i.creditor();
        String kind = String.valueOf(c.get("kind"));
        ScheduleSpec schedule = new ScheduleSpec(null, null, null, null, null, null, i.instructionId(), occurrence);
        return switch (kind) {
            case "ACCOUNT" -> {
                String bank = text(c, "bankCode");
                if (bank == null) {
                    yield new StartPayment(tenant, i.partyId(), i.paymentType(), i.debtorAccountId(), text(c, "accountNumber"), null, i.amount(),
                            i.remittance(), null, null, null, null, limitChannel, null, null, null, schedule);
                }
                yield new StartPayment(tenant, i.partyId(), i.paymentType(), i.debtorAccountId(), null,
                        ExternalCreditor.ofPlan(text(c, "accountNumber"), bank, text(c, "name")), i.amount(), i.remittance(), null, null, null,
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
