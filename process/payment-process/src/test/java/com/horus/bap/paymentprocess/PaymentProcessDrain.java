package com.horus.bap.paymentprocess;

import static org.awaitility.Awaitility.await;

import com.horus.bap.paymentprocess.application.port.out.CaseStore;
import com.horus.bap.paymentprocess.domain.model.PaymentCase;
import io.github.dhluong90.bpm.process.api.ProcessEngine;
import java.time.Duration;
import java.util.List;
import java.util.Set;
import java.util.concurrent.ConcurrentHashMap;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.security.core.authority.SimpleGrantedAuthority;
import org.springframework.security.core.context.SecurityContextHolder;
import org.springframework.security.oauth2.jwt.Jwt;
import org.springframework.security.oauth2.server.resource.authentication.JwtAuthenticationToken;
import org.springframework.test.web.servlet.MvcResult;
import tools.jackson.databind.ObjectMapper;

/**
 * Waits on the Process Engine for the payment-order processes a flow test started through the API.
 *
 * <p>The case leaves {@code PENDING} before the process ends (the completion alert is sent after "Record completed
 * case"), so a test that waits on the case status alone can assert before the last call, and a payment it leaves
 * running keeps calling the shared fakes during the next test. A flow test tracks every accepted payment, waits for
 * its process with {@link #awaitEnded} before asserting, and calls {@link #drain} after each test. A payment whose
 * process never ends (an incident, a lost wake-up) fails the test instead of leaking into the next one.
 */
final class PaymentProcessDrain {

    private static final String TENANT = "bank-a";
    private static final Duration TIMEOUT = Duration.ofSeconds(40);

    private final CaseStore cases;
    private final ProcessEngine engine;
    private final ObjectMapper json;
    private final Set<String> started = ConcurrentHashMap.newKeySet();

    PaymentProcessDrain(CaseStore cases, ProcessEngine engine, ObjectMapper json) {
        this.cases = cases;
        this.engine = engine;
        this.json = json;
    }

    /** Tracks the payment of an accepted start (202) or of a replay (200); a refusal starts nothing. */
    MvcResult track(MvcResult start) throws Exception {
        int status = start.getResponse().getStatus();
        if (status == 202 || status == 200) {
            started.add(json.readTree(start.getResponse().getContentAsString()).get("paymentId").asString());
        }
        return start;
    }

    /** Waits until the payment-order process of this payment is no longer running, as the engine reports it. */
    void awaitEnded(String paymentId) {
        Jwt jwt = Jwt.withTokenValue("t").header("alg", "none").claim("tenant_id", TENANT).claim("sub", "test").build();
        // Read-only: ROLE_PAYMENT_OPS holds processes:read (application.yml).
        SecurityContextHolder.getContext().setAuthentication(
                new JwtAuthenticationToken(jwt, List.of(new SimpleGrantedAuthority("ROLE_PAYMENT_OPS"))));
        try {
            await("payment-order process of " + paymentId).atMost(TIMEOUT).pollInterval(Duration.ofMillis(100))
                    .pollInSameThread().until(() -> cases.find(TENANT, paymentId).map(PaymentCase::instanceId)
                            .map(instanceId -> !"RUNNING".equals(engine.instance(instanceId).status())).orElse(false));
        } finally {
            SecurityContextHolder.clearContext();
        }
    }

    /** Waits until the case of a payment for a later date listens for its day: before that the process reads the order itself (#740). */
    void awaitListening(JdbcClient jdbc, String paymentId) {
        String instance = cases.find(TENANT, paymentId).map(PaymentCase::instanceId).orElseThrow();
        await("the case of " + paymentId + " listens for its day").atMost(TIMEOUT).pollInterval(Duration.ofMillis(50))
                .until(() -> jdbc.sql("select count(*) from pre_message_subscription where instance_id = :i and message_name = :e")
                        .param("i", instance).param("e", "payments.order.activated.v2").query(Integer.class).single() == 1);
    }

    /** Waits for every payment tracked so far, then forgets them. */
    void drain() {
        try {
            started.forEach(this::awaitEnded);
        } finally {
            started.clear();
        }
    }
}
