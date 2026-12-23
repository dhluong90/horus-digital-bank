package com.horus.bap.paymentprocess.application.service;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import com.horus.bap.commons.money.Money;
import com.horus.bap.paymentprocess.application.port.out.OrdersV2Gateway;
import java.lang.reflect.Proxy;
import java.time.Clock;
import java.time.Duration;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import org.junit.jupiter.api.Test;

/** #564: the per-payment cap the pay-limits rule gives is enforced in the reserve-limit step, before any call to payments. */
class PerPaymentLimitTest {

    private static final Money DAILY = Money.ofMinor("SGD", 200_000);
    private static final Money CAP = Money.ofMinor("SGD", 50_000);

    private final List<String> sent = new ArrayList<>();

    private OrderV2StepsService steps() {
        OrdersV2Gateway gateway = (OrdersV2Gateway) Proxy.newProxyInstance(getClass().getClassLoader(),
                new Class<?>[] {OrdersV2Gateway.class}, (p, m, a) -> {
                    sent.add(m.getName());
                    return new OrdersV2Gateway.Reserved("lim_1");
                });
        return new OrderV2StepsService(gateway, null, new OrderV2StepsService.HubWaitPolicy(Duration.ofSeconds(20), 3,
                Duration.ofMinutes(30), Duration.ofSeconds(5), Duration.ofSeconds(5)), Clock.systemUTC());
    }

    private Map<String, Object> reserve(long amountMinor, Money cap) {
        return steps().reserveLimit("bank-a", "k", "C-1001", "SG_FAMILY_ALLOWANCE", "pmt_1", Money.ofMinor("SGD", amountMinor), DAILY,
                cap, "PWA");
    }

    /** Satish sends his mother S$600 of family allowance in one payment; the rule caps one payment at S$500. */
    @Test
    void aPaymentAboveThePerPaymentLimitIsRefusedWithItsOwnCodeAndNothingIsSent() {
        Map<String, Object> r = reserve(60_000, CAP);

        assertThat(r.get("outcome")).isEqualTo("EXCEEDED");
        assertThat(r.get("reasonCode")).isEqualTo("PER_PAYMENT_LIMIT_EXCEEDED");
        assertThat(r.get("reasonMessage").toString()).contains("per-payment limit").contains("SGD 500.00");
        assertThat(sent).isEmpty();
    }

    @Test
    void aPaymentAtThePerPaymentLimitPasses() {
        assertThat(reserve(50_000, CAP).get("outcome")).isEqualTo("RESERVED");
        assertThat(sent).containsExactly("reserveLimit");
    }

    @Test
    void aPaymentBelowThePerPaymentLimitPasses() {
        assertThat(reserve(40_000, CAP).get("outcome")).isEqualTo("RESERVED");
    }

    @Test
    void aTypeWithoutAPerPaymentLimitIsUnaffected() {
        assertThat(reserve(150_000, null).get("outcome")).isEqualTo("RESERVED");
        assertThat(sent).containsExactly("reserveLimit");
    }

    @Test
    void aCapInAnotherCurrencyFailsClosed() {
        assertThatThrownBy(() -> reserve(10_000, Money.ofMinor("USD", 50_000))).isInstanceOf(IllegalArgumentException.class);
        assertThat(sent).isEmpty();
    }
}
