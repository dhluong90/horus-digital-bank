package com.horus.bap.paymentprocess.adapter.out.http;

import com.horus.bap.commons.money.Money;
import com.horus.bap.commons.web.ServiceTokenProvider;
import com.horus.bap.paymentprocess.application.port.out.StandingInstructions;
import java.util.Map;
import java.util.Optional;
import org.springframework.web.client.RestClient;
import org.springframework.web.client.RestClientResponseException;

/** Reads a standing instruction from {@code payments} ({@code /api/v1/standing-instructions}, #312). */
public class RestStandingInstructions implements StandingInstructions {

    private static final String BASE = "/api/v1/standing-instructions";

    private final RestClient client;
    private final ServiceTokenProvider tokens;

    public RestStandingInstructions(RestClient.Builder builder, DownstreamProperties props, ServiceTokenProvider tokens) {
        this.client = HttpSupport.client(builder, props.paymentsUrl(), props);
        this.tokens = tokens;
    }

    record DebtorReply(String accountId) {
    }

    record InstructionReply(String instructionId, String partyId, String paymentType, String status, DebtorReply debtorAccount,
                            HttpSupport.MoneyDto amount, Map<String, Object> creditor, String remittance, LastDue lastDue) {
        Instruction toInstruction() {
            Money money = amount == null ? null : amount.toMoney();
            return new Instruction(instructionId, partyId, paymentType, status, debtorAccount == null ? null : debtorAccount.accountId(),
                    money, creditor == null ? Map.of() : creditor, remittance, lastDue);
        }
    }

    record ReferenceReply(String billReference) {
    }

    record MissedBody(String partyId, String reason) {
    }

    @Override
    public Optional<String> billReference(String tenantId, String instructionId, String partyId) {
        try {
            ReferenceReply r = HttpSupport.call("payments", () -> client.get().uri(BASE + "/{id}/bill-reference?partyId={p}", instructionId, partyId)
                    .headers(h -> HttpSupport.headers(h, tokens, tenantId, null, null)).retrieve().body(ReferenceReply.class));
            return Optional.ofNullable(r).map(ReferenceReply::billReference).filter(s -> !s.isBlank());
        } catch (RestClientResponseException e) {
            if (HttpSupport.is(e, 404)) {
                return Optional.empty();
            }
            throw e;
        }
    }

    @Override
    public void reportMissed(String tenantId, String instructionId, String partyId, int occurrence, String reason) {
        // The key is stable: the same occurrence and reason is one report, however often the event is delivered.
        String key = "miss-" + instructionId + "-" + occurrence + "-" + reason;
        HttpSupport.call("payments", () -> client.post().uri(BASE + "/{id}/occurrences/{o}:miss", instructionId, occurrence)
                .headers(h -> HttpSupport.headers(h, tokens, tenantId, null, key)).body(new MissedBody(partyId, reason))
                .retrieve().toBodilessEntity());
    }

    @Override
    public Optional<Instruction> find(String tenantId, String instructionId, String partyId, int occurrence) {
        try {
            InstructionReply r = HttpSupport.call("payments", () -> client.get()
                    .uri(BASE + "/{id}?partyId={p}&occurrence={o}", instructionId, partyId, occurrence)
                    .headers(h -> HttpSupport.headers(h, tokens, tenantId, null, null)).retrieve().body(InstructionReply.class));
            return Optional.ofNullable(r).map(InstructionReply::toInstruction);
        } catch (RestClientResponseException e) {
            if (HttpSupport.is(e, 404)) {
                return Optional.empty();
            }
            throw e;
        }
    }
}
