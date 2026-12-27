package com.horus.bap.payments.adapter.in.web;

import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.Mockito.mock;

import com.horus.bap.payments.config.OperatorProperties;
import com.horus.bap.payments.config.OperatorSession;
import com.horus.bap.payments.config.OpsAccess;
import com.horus.bap.payments.config.OpsProperties;
import java.util.List;
import java.util.Map;
import org.assertj.core.api.ThrowableAssert.ThrowingCallable;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;
import org.springframework.boot.context.properties.bind.Binder;
import org.springframework.context.annotation.AnnotationConfigApplicationContext;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.mock.env.MockEnvironment;
import org.springframework.security.access.AccessDeniedException;
import org.springframework.security.config.annotation.method.configuration.EnableMethodSecurity;
import org.springframework.security.core.authority.SimpleGrantedAuthority;
import org.springframework.security.core.context.SecurityContextHolder;
import org.springframework.security.oauth2.jwt.Jwt;
import org.springframework.security.oauth2.server.resource.authentication.JwtAuthenticationToken;

/** Who reads what in the back office (D-158): repair cases and money cases are for a maker or a checker, the match is for a viewer too. */
class OpsReadRolesTest {

    @Configuration
    @EnableMethodSecurity(proxyTargetClass = true)
    static class Wiring {

        @Bean
        OpsAccess opsAccess() {
            Binder defaults = Binder.get(new MockEnvironment());
            return new OpsAccess(new OperatorSession(defaults.bindOrCreate("payments.operator", OperatorProperties.class)),
                    defaults.bindOrCreate("payments.ops", OpsProperties.class));
        }

        @Bean
        RepairController repair() {
            return mock(RepairController.class, i -> reached());
        }

        @Bean
        MatchController match() {
            return mock(MatchController.class, i -> reached());
        }

        private static Object reached() {
            throw new Reached();
        }
    }

    /** The call passed the role check and came to the controller. */
    static final class Reached extends RuntimeException {
    }

    private final AnnotationConfigApplicationContext context = new AnnotationConfigApplicationContext(Wiring.class);
    private final RepairController repair = context.getBean(RepairController.class);
    private final MatchController match = context.getBean(MatchController.class);

    @AfterEach
    void signOut() {
        SecurityContextHolder.clearContext();
        context.close();
    }

    private static void signIn(String who, String role, String... scopes) {
        Jwt jwt = Jwt.withTokenValue("t").header("alg", "none").subject(who).claim("tenant_id", "bank-a").claim("azp", "payments-operator")
                .claim("preferred_username", who).claim("realm_access", Map.of("roles", List.of("payments-operator", role))).build();
        SecurityContextHolder.getContext().setAuthentication(new JwtAuthenticationToken(jwt,
                java.util.Arrays.stream(scopes).map(s -> new SimpleGrantedAuthority("SCOPE_" + s)).toList()));
    }

    private List<ThrowingCallable> caseReads() {
        return List.of(() -> repair.list(null, null, null, 25), () -> repair.get("rpr_1"), () -> match.moneyCases(null, 25));
    }

    @Test
    void aViewerReadsTheMatchButNoRepairCaseAndNoMoneyCase() {
        signIn("mei", "payments-ops-viewer", "svc:payments.ops.read");
        caseReads().forEach(read -> assertThatThrownBy(read).isInstanceOf(AccessDeniedException.class));
        assertThatThrownBy(() -> match.runs(null, null, 25)).isInstanceOf(Reached.class);
    }

    @ParameterizedTest
    @ValueSource(strings = {"payments-ops-maker", "payments-ops-checker"})
    void aMakerAndACheckerReadThem(String role) {
        signIn("aisha", role, "svc:payments.ops.read");
        caseReads().forEach(read -> assertThatThrownBy(read).isInstanceOf(Reached.class));
    }

    @Test
    void theRoleWithoutTheReadScopeIsRefused() {
        signIn("aisha", "payments-ops-maker", "svc:payments.ops.make");
        caseReads().forEach(read -> assertThatThrownBy(read).isInstanceOf(AccessDeniedException.class));
    }
}
