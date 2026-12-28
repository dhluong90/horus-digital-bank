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
import org.junit.jupiter.params.provider.CsvSource;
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

/** Who reads what in the back office (D-158): cases, holds, switches and their audit are for a maker or a checker, the match is for a viewer too. */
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

        @Bean
        CallBackHoldController holds() {
            return mock(CallBackHoldController.class, i -> reached());
        }

        @Bean
        KillSwitchController switches() {
            return mock(KillSwitchController.class, i -> reached());
        }

        @Bean
        ControlController controls() {
            return mock(ControlController.class, i -> reached());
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

    private final CallBackHoldController holds = context.getBean(CallBackHoldController.class);
    private final KillSwitchController switches = context.getBean(KillSwitchController.class);
    private final ControlController controls = context.getBean(ControlController.class);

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
        assertThatThrownBy(() -> match.missed()).isInstanceOf(Reached.class);
    }

    @ParameterizedTest
    @ValueSource(strings = {"payments-ops-maker", "payments-ops-checker"})
    void aMakerAndACheckerReadThem(String role) {
        signIn("aisha", role, "svc:payments.ops.read");
        caseReads().forEach(read -> assertThatThrownBy(read).isInstanceOf(Reached.class));
    }

    private List<ThrowingCallable> controlReads() {
        return List.of(() -> holds.list(null, 50), () -> holds.get("pmt_1"), () -> switches.list(null), () -> switches.get("ksc_1"),
                () -> switches.inForce(), () -> controls.listAudit(null, 50));
    }

    @ParameterizedTest
    @CsvSource({"payments-ops-viewer, false", "payments-ops-maker, true", "payments-ops-checker, true"})
    void holdsSwitchesAndTheirAuditAreForAMakerAndAChecker(String role, boolean reads) {
        // The viewer's token holds the scopes here, as a mistaken realm mapping would give them: the role alone refuses.
        signIn("op", role, "svc:payments.callback-ops", "payments:operator");
        controlReads().forEach(read -> assertThatThrownBy(read).isInstanceOf(reads ? Reached.class : AccessDeniedException.class));
    }

    @Test
    void theRoleWithoutTheReadScopeIsRefused() {
        signIn("aisha", "payments-ops-maker", "svc:payments.ops.make");
        caseReads().forEach(read -> assertThatThrownBy(read).isInstanceOf(AccessDeniedException.class));
    }
}
