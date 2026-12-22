package com.horus.bap.paymentprocess.adapter.out.rules;

import com.horus.bap.paymentprocess.application.port.out.LimitDecisionLookup;
import com.horus.bap.paymentprocess.application.port.out.LoggedDecisionLookup;
import com.horus.bap.paymentprocess.domain.model.LimitDecision;
import io.github.dhluong90.bpm.rules.api.DecisionLogService;
import io.github.dhluong90.bpm.rules.api.LoggedDecision;
import io.github.dhluong90.bpm.rules.api.VersionService;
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
public class EngineLimitDecisionLookup implements LimitDecisionLookup, LoggedDecisionLookup {

    private static final String READ_LOG = "rules:log:read";
    private static final String READ_RULES = "rules:read";

    private final DecisionLogService log;
    private final VersionService versions;

    public EngineLimitDecisionLookup(DecisionLogService log) {
        this(log, null);
    }

    public EngineLimitDecisionLookup(DecisionLogService log, VersionService versions) {
        this.log = log;
        this.versions = versions;
    }

    @Override
    public Optional<Logged> find(String tenantId, String decisionId) {
        return asService(tenantId, () -> {
            LoggedDecision d = log.get(decisionId);
            if (d == null) {
                return Optional.<Logged>empty();
            }
            String ruleId = d.matchedRuleIds() == null || d.matchedRuleIds().isEmpty() ? null : d.matchedRuleIds().get(0);
            return Optional.of(new Logged(d.ruleSet(), d.version(), d.outcome(), ruleId, d.evaluatedAt(), publishedAt(d.ruleSet(), d.version())));
        });
    }

    /** When the rule set version was approved and so came into force; null when the version cannot be read. */
    private Instant publishedAt(String ruleSet, int version) {
        if (versions == null) {
            return null;
        }
        try {
            return versions.find(ruleSet, version, false).map(v -> v.approvedAt() != null ? v.approvedAt() : v.effectiveFrom()).orElse(null);
        } catch (RuntimeException e) {
            return null;
        }
    }

    @Override
    public Optional<LimitDecision> byDecisionId(String tenantId, String decisionId) {
        return asService(tenantId, () -> {
            LoggedDecision d = log.get(decisionId);
            if (d == null) {
                return Optional.<LimitDecision>empty();
            }
            String ruleId = d.matchedRuleIds() == null || d.matchedRuleIds().isEmpty() ? null : d.matchedRuleIds().get(0);
            return Optional.of(new LimitDecision(d.ruleSet(), d.version(), d.outcome(), ruleId));
        });
    }

    private static <T> T asService(String tenantId, java.util.function.Supplier<T> read) {
        SecurityContext previous = SecurityContextHolder.getContext();
        SecurityContext own = SecurityContextHolder.createEmptyContext();
        own.setAuthentication(serviceIdentity(tenantId));
        SecurityContextHolder.setContext(own);
        try {
            return read.get();
        } finally {
            SecurityContextHolder.setContext(previous);
        }
    }

    private static Authentication serviceIdentity(String tenantId) {
        Instant now = Instant.now();
        Jwt jwt = Jwt.withTokenValue("payment-process").header("alg", "none").subject("payment-process")
                .claim("tenant_id", tenantId).issuedAt(now).expiresAt(now.plusSeconds(60)).build();
        return new JwtAuthenticationToken(jwt, List.of(new SimpleGrantedAuthority(READ_LOG), new SimpleGrantedAuthority(READ_RULES)));
    }
}
