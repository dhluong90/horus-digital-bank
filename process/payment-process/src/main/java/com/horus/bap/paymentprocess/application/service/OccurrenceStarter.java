package com.horus.bap.paymentprocess.application.service;

import com.horus.bap.paymentprocess.application.port.in.PaymentUseCase;
import com.horus.bap.paymentprocess.application.port.in.PaymentUseCase.StartPayment;
import com.horus.bap.paymentprocess.application.port.out.OccurrenceStarts;
import com.horus.bap.paymentprocess.application.port.out.StandingInstructions;
import com.horus.bap.paymentprocess.application.port.out.StandingInstructions.Instruction;
import com.horus.bap.paymentprocess.domain.model.ExternalCreditor;
import com.horus.bap.paymentprocess.domain.model.ScheduleSpec;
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

    /** @param limitChannel the channel of the bank's caps that applies to a payment no customer is making, MOBILE, WEB or empty (the strictest) */
    public OccurrenceStarter(StandingInstructions instructions, OccurrenceStarts starts, PaymentUseCase payments, ObjectMapper json,
                             String limitChannel) {
        this.instructions = Objects.requireNonNull(instructions);
        this.starts = Objects.requireNonNull(starts);
        this.payments = Objects.requireNonNull(payments);
        this.json = Objects.requireNonNull(json);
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
        if (!starts.claim(tenant, id, occurrence)) {
            return Result.DUPLICATE;
        }
        try {
            Instruction i = instructions.find(tenant, id, party).orElse(null);
            if (i == null || !i.active() || !party.equals(i.partyId())) {
                starts.release(tenant, id, occurrence);
                LOG.info("occurrence {} of {} not started: the instruction is gone or no longer active", occurrence, id);
                return Result.SKIPPED;
            }
            StartPayment start = startOf(tenant, i, occurrence);
            if (start == null) {
                LOG.warn("occurrence {} of {} not started: creditor kind {} cannot repeat", occurrence, id, i.creditor().get("kind"));
                return Result.SKIPPED;
            }
            String paymentId = payments.start(start).paymentId();
            starts.started(tenant, id, occurrence, paymentId);
            return Result.STARTED;
        } catch (RuntimeException e) {
            starts.release(tenant, id, occurrence);
            throw e;
        }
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
                        ExternalCreditor.of(text(c, "accountNumber"), bank, text(c, "name")), i.amount(), i.remittance(), null, null, null,
                        null, limitChannel, null, null, null, schedule);
            }
            case "BILLER" -> new StartPayment(tenant, i.partyId(), i.paymentType(), i.debtorAccountId(), null, null, i.amount(),
                    i.remittance(), null, null, null, null, limitChannel, null, text(c, "billerCode"), text(c, "billReference"), schedule);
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
