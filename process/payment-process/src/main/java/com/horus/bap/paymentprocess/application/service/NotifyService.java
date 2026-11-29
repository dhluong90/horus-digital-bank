package com.horus.bap.paymentprocess.application.service;

import com.horus.bap.commons.money.Money;
import com.horus.bap.paymentprocess.application.port.in.NotifySteps;
import com.horus.bap.paymentprocess.application.port.out.CustomerGateway;
import com.horus.bap.paymentprocess.application.port.out.CustomerGateway.AlertCommand;
import com.horus.bap.paymentprocess.application.port.out.LimitDecisionLookup;
import com.horus.bap.paymentprocess.domain.model.StageDecision;
import com.horus.bap.paymentprocess.domain.model.SubprocessResult;
import java.util.List;
import java.util.Map;

/** Coordinates notification rule result assembly and alert dispatch for {@code pay-notify-v1}. */
public class NotifyService implements NotifySteps {

    private final CustomerGateway customers;
    private final LimitDecisionLookup decisions;

    public NotifyService(CustomerGateway customers, LimitDecisionLookup decisions) {
        this.customers = customers;
        this.decisions = decisions;
    }

    @Override
    public String sendAlert(String tenantId, String key, String partyId, String channel, String event,
                            String template, String message, Money amount, String payeeNameMasked, String reference) {
        var sent = customers.sendAlert(tenantId, key, new AlertCommand(
                partyId, channel, event, template, message, amount, payeeNameMasked, reference));
        return sent.alertId();
    }

    @Override
    public SubprocessResult buildResult(String tenantId, boolean sent, String decisionId,
                                        String alertId, String channel, String template) {
        List<StageDecision> applied = decisionId == null || decisionId.isBlank()
                ? List.of()
                : decisions.byDecisionId(tenantId, decisionId)
                        .map(d -> List.of(new StageDecision(d.ruleSet(), d.ruleSetVersion(), d.ruleId())))
                        .orElse(List.of());
        if (!sent) {
            return SubprocessResult.ok("SKIPPED", applied, Map.of());
        }
        return SubprocessResult.ok("SENT", applied, Map.of(
                "alertId", nonNull(alertId),
                "channel", nonNull(channel),
                "template", nonNull(template)));
    }

    private static String nonNull(String value) {
        return value == null ? "" : value;
    }
}
