package com.horus.bap.paymentprocess.adapter.out.process;

import com.horus.bap.paymentprocess.application.port.out.ProcessLauncher;
import com.horus.bap.paymentprocess.domain.model.PaymentCase;
import io.github.dhluong90.bpm.process.api.ProcessEngine;
import io.github.dhluong90.bpm.process.api.StartRequest;
import java.util.LinkedHashMap;
import java.util.Map;

/** Starts the {@code payment-order} process in the embedded Process Engine, in the caller's transaction. */
public class EngineProcessLauncher implements ProcessLauncher {

    public static final String DEFINITION_KEY = "payment-order";

    private final ProcessEngine engine;

    public EngineProcessLauncher(ProcessEngine engine) {
        this.engine = engine;
    }

    @Override
    public String start(PaymentCase c) {
        Map<String, Object> vars = new LinkedHashMap<>();
        vars.put("tenantId", c.tenantId());
        vars.put("paymentId", c.paymentId());
        vars.put("paymentType", c.paymentType());
        vars.put("customerId", c.customerId());
        vars.put("debtorAccountId", c.debtorAccountId());
        vars.put("creditorAccountId", c.creditorAccountId());
        vars.put("currency", c.amount().currency().getCurrencyCode());
        vars.put("amountMinor", c.amount().minorUnits());
        vars.put("remittance", c.remittanceInformation() == null ? "" : c.remittanceInformation());
        vars.put("endToEndId", c.endToEndId() == null ? "" : c.endToEndId());
        vars.put("uetr", c.uetr());
        vars.put("stage", c.stage());
        vars.put("profileVersion", c.profileVersion());
        vars.put("attempts", c.attempts());
        vars.put("reservations", c.reservations());
        vars.put("limit", c.limit());
        vars.put("reserve", c.reserve());
        vars.put("screen", c.screen());
        return engine.start(StartRequest.of(DEFINITION_KEY).withBusinessKey(c.paymentId()).withVariables(vars)
                .withIdempotencyKey("pay:" + c.paymentId())).id();
    }
}
