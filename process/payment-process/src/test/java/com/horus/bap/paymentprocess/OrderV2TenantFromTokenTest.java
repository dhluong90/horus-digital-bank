package com.horus.bap.paymentprocess;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.verifyNoInteractions;
import static org.mockito.Mockito.when;

import com.horus.bap.paymentprocess.adapter.in.process.OrderV2ProcessSteps;
import com.horus.bap.paymentprocess.application.port.in.OrderV2Steps;
import com.horus.bap.paymentprocess.application.port.out.OrdersV2Gateway.Order;
import io.github.dhluong90.bpm.process.spi.AdapterCall;
import io.github.dhluong90.bpm.process.spi.AdapterResult;
import io.github.dhluong90.bpm.process.spi.ServiceAdapter;
import java.time.Instant;
import java.util.HashMap;
import java.util.Map;
import java.util.function.Function;
import java.util.stream.Stream;
import org.junit.jupiter.api.Test;

/** The tenant of every remote payment step is the token's; a disagreeing tenantId variable fails the step (#376). */
class OrderV2TenantFromTokenTest {

    private static final Map<String, Function<OrderV2Steps, ServiceAdapter>> STEPS = Map.of(
            "validate", OrderV2ProcessSteps::validate,
            "reject", OrderV2ProcessSteps::reject,
            "releaseLimit", OrderV2ProcessSteps::releaseLimit,
            "authorise", OrderV2ProcessSteps::authorise,
            "submitToHub", OrderV2ProcessSteps::submitToHub,
            "hubCheck", OrderV2ProcessSteps::hubCheck,
            "create", OrderV2ProcessSteps::create,
            "reserveLimit", OrderV2ProcessSteps::reserveLimit);

    private static AdapterCall call(String tokenTenant, String variableTenant) {
        Map<String, Object> in = new HashMap<>();
        in.put("paymentId", "pmt_1");
        in.put("reasonCode", "R1");
        in.put("currency", "SGD");
        in.put("amountMinor", 1000);
        if (variableTenant != null) {
            in.put("tenantId", variableTenant);
        }
        return new AdapterCall(tokenTenant, "inst-1", "step", "pmt_1", "job-1", "att-1", "tok-1", 1,
                Instant.parse("2026-12-11T12:00:00Z"), in);
    }

    @Test
    void everyStepFailsClosedWhenTheVariableNamesAnotherBank() {
        for (var e : STEPS.entrySet()) {
            OrderV2Steps steps = mock(OrderV2Steps.class);
            AdapterResult r = e.getValue().apply(steps).execute(call("bank-a", "bank-b"));
            assertThat(r).as(e.getKey()).isInstanceOfSatisfying(AdapterResult.Failed.class, f -> {
                assertThat(f.errorCode()).isEqualTo("TENANT_MISMATCH");
                assertThat(f.detail()).doesNotContain("bank-a").doesNotContain("bank-b");
            });
            verifyNoInteractions(steps);
        }
    }

    @Test
    void theTokenTenantIsUsedWhenNoVariableIsSet() {
        OrderV2Steps steps = mock(OrderV2Steps.class);
        when(steps.validate(any(), any(), any())).thenReturn(mock(Order.class));
        OrderV2ProcessSteps.validate(steps).execute(call("bank-a", null));
        verify(steps).validate(eq("bank-a"), any(), eq("pmt_1"));
    }

    @Test
    void aVariableEqualToTheTokenTenantChangesNothing() {
        OrderV2Steps steps = mock(OrderV2Steps.class);
        when(steps.validate(any(), any(), any())).thenReturn(mock(Order.class));
        OrderV2ProcessSteps.validate(steps).execute(call("bank-a", "bank-a"));
        verify(steps).validate(eq("bank-a"), any(), eq("pmt_1"));
    }
}
