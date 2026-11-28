package com.horus.bap.paymentprocess;

import static org.assertj.core.api.Assertions.assertThat;

import com.horus.bap.paymentprocess.domain.model.SubprocessEnvelope;
import com.horus.bap.paymentprocess.domain.model.SubprocessResult;
import io.github.dhluong90.bpm.process.api.ProcessEngine;
import io.github.dhluong90.bpm.process.api.ProcessInstance;
import io.github.dhluong90.bpm.process.api.StartRequest;
import java.time.Duration;
import java.util.LinkedHashMap;
import java.util.Map;

/**
 * Reusable test kit to invoke a single payment subprocess against the embedded Process Engine and assert its {@code result}
 * contract (W01 / ADR-0007).
 */
public final class SubprocessContractKit {

    private final ProcessEngine engine;

    public SubprocessContractKit(ProcessEngine engine) {
        this.engine = engine;
    }

    public SubprocessResult run(String subprocessKey, String businessKey, SubprocessEnvelope envelope, Map<String, Object> inputs)
            throws InterruptedException {
        Map<String, Object> vars = new LinkedHashMap<>(envelope.toVariables());
        if (inputs != null) {
            vars.putAll(inputs);
        }
        ProcessInstance started = engine.start(StartRequest.of(subprocessKey)
                .withBusinessKey(businessKey)
                .withVariables(vars)
                .withIdempotencyKey("kit-" + subprocessKey + "-" + businessKey + "-" + envelope.occurrence()));

        long deadline = System.nanoTime() + Duration.ofSeconds(15).toNanos();
        ProcessInstance current = engine.instance(started.id());
        while (System.nanoTime() < deadline && "RUNNING".equals(current.status())) {
            Thread.sleep(25);
            current = engine.instance(started.id());
        }
        assertThat(current.status()).as("subprocess %s status", subprocessKey).isEqualTo("COMPLETED");
        return SubprocessResult.fromMap(current.variables().get("result"));
    }
}
