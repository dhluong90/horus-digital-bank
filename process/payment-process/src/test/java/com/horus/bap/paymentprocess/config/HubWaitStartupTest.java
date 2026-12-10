package com.horus.bap.paymentprocess.config;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyBoolean;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

import com.horus.bap.paymentprocess.adapter.in.process.OrderV2ProcessSteps;
import com.horus.bap.paymentprocess.application.port.in.OrderV2Steps;
import io.github.dhluong90.bpm.process.spi.ServiceCall;
import java.util.Map;
import org.junit.jupiter.api.Test;
import org.springframework.boot.autoconfigure.context.ConfigurationPropertiesAutoConfiguration;
import org.springframework.boot.autoconfigure.AutoConfigurations;
import org.springframework.boot.context.properties.EnableConfigurationProperties;
import org.springframework.boot.test.context.runner.ApplicationContextRunner;
import org.springframework.context.annotation.Configuration;

/** The hub wait settings at startup (#285 review): out of bounds stops the service; the tenant comes from the token. */
class HubWaitStartupTest {

    @Configuration
    @EnableConfigurationProperties(HubWaitProperties.class)
    static class Props {
    }

    private final ApplicationContextRunner runner = new ApplicationContextRunner()
            .withConfiguration(AutoConfigurations.of(ConfigurationPropertiesAutoConfiguration.class))
            .withUserConfiguration(Props.class);

    @Test
    void theDefaultsStart() {
        runner.run(ctx -> assertThat(ctx).hasNotFailed().hasSingleBean(HubWaitProperties.class));
    }

    @Test
    void aPendingDeadlineTypoStopsTheServiceAtStartup() {
        runner.withPropertyValues("payment-process.hub-wait.pending-deadline=PT720H").run(ctx -> assertThat(ctx).hasFailed()
                .getFailure().rootCause().hasMessageContaining("pendingDeadline must be at most PT24H"));
    }

    @Test
    void aBankOverrideOutOfBoundsStopsTheServiceAtStartup() {
        runner.withPropertyValues("payment-process.hub-wait.tenants.bank-b.tick=PT10M").run(ctx -> assertThat(ctx).hasFailed()
                .getFailure().rootCause().hasMessageContaining("payment-process.hub-wait.tenants.bank-b: tick must be at most PT5M"));
    }

    @Test
    void theTickStepTakesTheTenantFromTheInstanceAndRefusesAVariableThatDisagrees() {
        OrderV2Steps steps = mock(OrderV2Steps.class);
        when(steps.hubTickDue(any(), any(), anyBoolean())).thenReturn(true);
        OrderV2ProcessSteps.hubTickDue(steps).handle(new ServiceCall("bank-a", "inst-1", "tick-due", "pmt_01", "att-1",
                Map.of("tenantId", "bank-a", "pending", false)));
        verify(steps).hubTickDue(eq("bank-a"), any(), eq(false));
        org.assertj.core.api.Assertions.assertThatThrownBy(() -> OrderV2ProcessSteps.hubTickDue(steps).handle(
                new ServiceCall("bank-a", "inst-1", "tick-due", "pmt_01", "att-1", Map.of("tenantId", "bank-b", "pending", false))))
                .hasMessageNotContaining("bank-b");
    }
}
