package com.horus.bap.paymentprocess;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.verifyNoInteractions;
import static org.mockito.Mockito.when;

import com.horus.bap.commons.money.Money;
import com.horus.bap.paymentprocess.adapter.in.process.OrderV2ProcessSteps;
import com.horus.bap.paymentprocess.adapter.in.process.PaymentProcessSteps;
import com.horus.bap.paymentprocess.adapter.in.process.SubprocessProcessSteps;
import com.horus.bap.paymentprocess.application.port.in.OrderV2Steps;
import com.horus.bap.paymentprocess.application.port.out.OrdersV2Gateway.Order;
import io.github.dhluong90.bpm.process.spi.AdapterCall;
import io.github.dhluong90.bpm.process.spi.AdapterResult;
import io.github.dhluong90.bpm.process.spi.ServiceAdapter;
import io.github.dhluong90.bpm.process.spi.ServiceCall;
import io.github.dhluong90.bpm.process.spi.ServiceTaskHandler;
import java.lang.reflect.Method;
import java.lang.reflect.Modifier;
import java.time.Instant;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import org.junit.jupiter.api.Test;

/** The tenant of every payment process step is the token's; a disagreeing or unusable tenant fails the step (#376). */
class OrderV2TenantFromTokenTest {

    /** Steps that read no tenant at all. */
    private static final Set<String> TENANT_FREE = Set.of("hubWaitStart", "echo", "buildReservations", "resolvePayeeName", "skipped", "checkDebitHardRules",
            "stepUpRefused", "refuseCreate");
    private static final Instant DEADLINE = Instant.parse("2026-12-11T12:00:00Z");

    private static Map<String, Object> inputs(String variableTenant) {
        Map<String, Object> in = new HashMap<>();
        in.put("paymentId", "pmt_1");
        in.put("reasonCode", "R1");
        in.put("currency", "SGD");
        in.put("amountMinor", 1000);
        if (variableTenant != null) {
            in.put("tenantId", variableTenant);
        }
        return in;
    }

    private static AdapterCall adapterCall(String tokenTenant, String variableTenant) {
        return new AdapterCall(tokenTenant, "inst-1", "step", "pmt_1", "job-1", "att-1", "tok-1", 1, DEADLINE, inputs(variableTenant));
    }

    private static ServiceCall serviceCall(String tokenTenant, String variableTenant) {
        return new ServiceCall(tokenTenant, "inst-1", "node", "pmt_1", "att-1", inputs(variableTenant));
    }

    /** Every public step factory of the three step classes that takes a port, built over a mock port. */
    private static List<Object[]> steps() throws Exception {
        List<Object[]> found = new ArrayList<>();
        for (Class<?> c : List.of(OrderV2ProcessSteps.class, PaymentProcessSteps.class, SubprocessProcessSteps.class)) {
            for (Method m : c.getDeclaredMethods()) {
                boolean factory = Modifier.isPublic(m.getModifiers()) && Modifier.isStatic(m.getModifiers())
                        && (ServiceAdapter.class.isAssignableFrom(m.getReturnType())
                                || ServiceTaskHandler.class.isAssignableFrom(m.getReturnType()));
                if (!factory || TENANT_FREE.contains(m.getName())) {
                    continue;
                }
                Object[] args = new Object[m.getParameterCount()];
                for (int i = 0; i < args.length; i++) {
                    args[i] = mock(m.getParameterTypes()[i]);
                }
                found.add(new Object[] { c.getSimpleName() + "." + m.getName(), m.invoke(null, args), args });
            }
        }
        return found;
    }

    private static void assertRefused(String label, Object step, Object[] ports, String token, String variable) {
        if (step instanceof ServiceAdapter a) {
            try {
                assertThat(a.execute(adapterCall(token, variable))).as(label).isInstanceOfSatisfying(AdapterResult.Failed.class, f -> {
                    assertThat(f.errorCode()).isEqualTo("TENANT_MISMATCH");
                    assertThat(f.retryable()).isFalse();
                    assertThat(f.detail()).doesNotContain("bank-a").doesNotContain("BANK-A").doesNotContain("pmt_1");
                });
            } catch (RuntimeException e) {
                assertThat(e.getClass().getSimpleName()).as(label).isEqualTo("TenantMismatchException");
            }
        } else {
            assertThatThrownBy(() -> ((ServiceTaskHandler) step).handle(serviceCall(token, variable))).as(label)
                    .hasMessageNotContaining("bank-a").hasMessageNotContaining("pmt_1")
                    .satisfies(e -> assertThat(e.getClass().getSimpleName()).isEqualTo("TenantMismatchException"));
        }
        for (Object port : ports) {
            verifyNoInteractions(port);
        }
    }

    @Test
    void everyStepIsFoundAndFailsClosedWhenTheVariableNamesAnotherBank() throws Exception {
        List<Object[]> all = steps();
        assertThat(all.size()).as("steps found by reflection").isGreaterThanOrEqualTo(20);
        for (Object[] s : all) {
            assertRefused((String) s[0], s[1], (Object[]) s[2], "bank-a", "bank-b");
        }
    }

    @Test
    void aCaseOnlyDifferenceIsADifferentTenant() throws Exception {
        for (Object[] s : steps()) {
            assertRefused((String) s[0], s[1], (Object[]) s[2], "bank-a", "BANK-A");
        }
    }

    @Test
    void aMissingOrBlankTokenTenantFailsClosedEvenWithAMatchingVariable() throws Exception {
        for (String token : new String[] { "", "  " }) {
            for (Object[] s : steps()) {
                assertRefused((String) s[0], s[1], (Object[]) s[2], token, token);
            }
        }
    }

    private static Order order() {
        return new Order("pmt_1", "VALIDATED", false, null, null, null, null, null, Money.ofMinor("SGD", 0));
    }

    @Test
    void theTokenTenantIsUsedWhenNoVariableIsSet() {
        OrderV2Steps steps = mock(OrderV2Steps.class);
        when(steps.validate(any(), any(), any())).thenReturn(order());
        OrderV2ProcessSteps.validate(steps).execute(adapterCall("bank-a", null));
        verify(steps).validate(eq("bank-a"), any(), eq("pmt_1"));
    }

    @Test
    void aVariableEqualToTheTokenTenantChangesNothing() {
        OrderV2Steps steps = mock(OrderV2Steps.class);
        when(steps.validate(any(), any(), any())).thenReturn(order());
        AdapterResult r = OrderV2ProcessSteps.validate(steps).execute(adapterCall("bank-a", "bank-a"));
        assertThat(r).isInstanceOf(AdapterResult.Completed.class);
        verify(steps).validate(eq("bank-a"), any(), eq("pmt_1"));
    }
}
