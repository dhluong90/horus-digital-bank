package com.horus.bap.paymentprocess.adapter.out.rules;

import com.horus.bap.paymentprocess.application.port.out.LimitDecisionLookup;
import com.horus.bap.paymentprocess.domain.model.LimitDecision;
import io.github.dhluong90.bpm.rules.api.DecisionLogService;
import io.github.dhluong90.bpm.rules.api.LoggedDecision;
import java.time.Instant;
import java.util.List;
import java.util.Optional;
import org.springframework.security.core.Authentication;
import org.springframework.security.core.authority.SimpleGrantedAuthority;
import org.springframework.security.core.context.SecurityContext;
import org.springframework.security.core.context.SecurityContextHolder;
import org.springframework.security.oauth2.jwt.Jwt;
import org.springframework.security.oauth2.server.resource.authentication.JwtAuthenticationToken;

/**
 * Reads the decision the Rule Engine logged: the rule set version that decided and the rule that matched. A process step
 * runs on an engine worker with no caller, so the read is made as this service itself, for the tenant of the payment and
 * with the one permission it needs.
 */
public class EngineLimitDecisionLookup implements LimitDecisionLookup {

    private static final String READ_LOG = "rules:log:read";

    private final DecisionLogService log;

    public EngineLimitDecisionLookup(DecisionLogService log) {
        this.log = log;
    }

    @Override
    public Optional<LimitDecision> byDecisionId(String tenantId, String decisionId) {
        SecurityContext previous = SecurityContextHolder.getContext();
        SecurityContext own = SecurityContextHolder.createEmptyContext();
        own.setAuthentication(serviceIdentity(tenantId));
        SecurityContextHolder.setContext(own);
        try {
            LoggedDecision d = log.get(decisionId);
            if (d == null) {
                return Optional.empty();
            }
            String ruleId = d.matchedRuleIds() == null || d.matchedRuleIds().isEmpty() ? null : d.matchedRuleIds().get(0);
            return Optional.of(new LimitDecision(d.ruleSet(), d.version(), d.outcome(), ruleId));
        } finally {
            SecurityContextHolder.setContext(previous);
        }
    }

    private static Authentication serviceIdentity(String tenantId) {
        Instant now = Instant.now();
        Jwt jwt = Jwt.withTokenValue("payment-process").header("alg", "none").subject("payment-process")
                .claim("tenant_id", tenantId).issuedAt(now).expiresAt(now.plusSeconds(60)).build();
        return new JwtAuthenticationToken(jwt, List.of(new SimpleGrantedAuthority(READ_LOG)));
    }
}
