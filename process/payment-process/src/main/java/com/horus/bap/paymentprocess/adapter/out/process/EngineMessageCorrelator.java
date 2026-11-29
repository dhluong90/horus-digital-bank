package com.horus.bap.paymentprocess.adapter.out.process;

import com.horus.bap.paymentprocess.application.port.out.ProcessMessageCorrelator;
import io.github.dhluong90.bpm.process.api.MessageNotCorrelatedException;
import io.github.dhluong90.bpm.process.api.MessageService;
import java.util.List;
import java.util.Map;
import org.springframework.security.core.authority.SimpleGrantedAuthority;
import org.springframework.security.core.context.SecurityContext;
import org.springframework.security.core.context.SecurityContextHolder;
import org.springframework.security.oauth2.jwt.Jwt;
import org.springframework.security.oauth2.server.resource.authentication.JwtAuthenticationToken;

/** Process-engine adapter for {@link ProcessMessageCorrelator}. */
public class EngineMessageCorrelator implements ProcessMessageCorrelator {

    private static final String CORRELATOR_ROLE = "ROLE_PAYMENT_CORRELATOR";

    private final MessageService messages;

    public EngineMessageCorrelator(MessageService messages) {
        this.messages = messages;
    }

    @Override
    public CorrelationOutcome correlate(
            String tenantId,
            String messageName,
            String correlationKey,
            Map<String, Object> variables,
            String idempotencyKey) {
        SecurityContext previous = SecurityContextHolder.getContext();
        try {
            if (tenantId != null && !tenantId.isBlank()) {
                SecurityContext scoped = SecurityContextHolder.createEmptyContext();
                Jwt jwt = Jwt.withTokenValue("internal-correlator")
                        .header("alg", "none")
                        .claim("tenant_id", tenantId)
                        .claim("sub", "payment-process-correlator")
                        .build();
                scoped.setAuthentication(new JwtAuthenticationToken(
                        jwt, List.of(new SimpleGrantedAuthority(CORRELATOR_ROLE))));
                SecurityContextHolder.setContext(scoped);
            }
            messages.correlate(messageName, correlationKey, variables, idempotencyKey);
            return CorrelationOutcome.DELIVERED;
        } catch (MessageNotCorrelatedException e) {
            return CorrelationOutcome.NOT_CORRELATED;
        } finally {
            SecurityContextHolder.setContext(previous);
        }
    }
}
