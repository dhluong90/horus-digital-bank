package com.horus.bap.paymentprocess.application.service;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import com.horus.bap.paymentprocess.application.port.out.StartTokenRegister;
import com.horus.bap.paymentprocess.application.service.StartTokenPolicy.Facts;
import java.time.Duration;
import java.time.Instant;
import java.util.ArrayList;
import java.util.HashSet;
import java.util.List;
import java.util.Set;
import org.junit.jupiter.api.Test;

/** ADR-0011 checks 4 to 7 on the start call, with Satish Kumar (C-1001, bank-a) as the customer. */
class StartTokenPolicyTest {

    static final Instant NOW = Instant.parse("2026-12-12T09:00:00Z");

    static class Memory implements StartTokenRegister {
        final Set<String> used = new HashSet<>();
        final List<String> refusals = new ArrayList<>();

        @Override
        public boolean consume(String tenantId, String jti, Instant retainUntil) {
            return used.add(tenantId + "/" + jti);
        }

        @Override
        public void recordRefusal(String tenantId, String reason, String azp, String customerId, String jti) {
            refusals.add(reason);
        }
    }

    final Memory register = new Memory();
    final StartTokenPolicy policy = new StartTokenPolicy(register, Set.of("payments-bff-svc"), Duration.ofSeconds(120), Duration.ofSeconds(60));

    static Facts token(String jti) {
        return new Facts(jti, "u-satish", "payments-bff-svc", "bank-a", "C-1001", NOW, NOW.plusSeconds(60), null, null);
    }

    @Test
    void satishsExchangedTokenGivesHisCustomerAndTenant() {
        var who = policy.verify(token("j-1"));
        assertThat(who.customerId()).isEqualTo("C-1001");
        assertThat(who.tenantId()).isEqualTo("bank-a");
    }

    @Test
    void theSameTokenIsRefusedASecondTimeEvenWithAnotherIdempotencyKeyBehindIt() {
        policy.verify(token("j-2"));
        assertThatThrownBy(() -> policy.verify(token("j-2"))).isInstanceOfSatisfying(StartTokenPolicy.Refused.class, e -> {
            assertThat(e.status()).isEqualTo(401);
            assertThat(e.code()).isEqualTo("TOKEN_INVALID");
        });
        assertThat(register.refusals).containsExactly("TOKEN_REPLAYED");
    }

    @Test
    void aHeaderNamingRohanIsRefusedAndAHeaderEqualToTheTokenIsHarmless() {
        var rohan = new Facts("j-3", "u-satish", "payments-bff-svc", "bank-a", "C-1001", NOW, NOW.plusSeconds(60), "bank-a", "C-1002");
        assertThatThrownBy(() -> policy.verify(rohan)).isInstanceOfSatisfying(StartTokenPolicy.Refused.class, e -> {
            assertThat(e.status()).isEqualTo(403);
            assertThat(e.code()).isEqualTo("CALLER_MISMATCH");
        });
        var otherBank = new Facts("j-4", "u-satish", "payments-bff-svc", "bank-a", "C-1001", NOW, NOW.plusSeconds(60), "bank-b", null);
        assertThatThrownBy(() -> policy.verify(otherBank)).isInstanceOf(StartTokenPolicy.Refused.class);
        var same = new Facts("j-5", "u-satish", "payments-bff-svc", "bank-a", "C-1001", NOW, NOW.plusSeconds(60), "bank-a", "C-1001");
        assertThat(policy.verify(same).customerId()).isEqualTo("C-1001");
    }

    @Test
    void aServiceTokenWithNoCustomerIsRefusedEvenWhenItHoldsTheOptionalStartScope() {
        var service = new Facts("j-6", "svc-account", "payments-bff-svc", "bank-a", null, NOW, NOW.plusSeconds(60), "bank-a", "C-1001");
        assertThatThrownBy(() -> policy.verify(service)).isInstanceOfSatisfying(StartTokenPolicy.Refused.class,
                e -> assertThat(e.status()).isEqualTo(403));
        assertThat(register.refusals).containsExactly("NOT_A_CUSTOMER_TOKEN");
    }

    @Test
    void aTokenOfAnotherClientIsRefused() {
        var other = new Facts("j-7", "u-satish", "customer-bff", "bank-a", "C-1001", NOW, NOW.plusSeconds(60), null, null);
        assertThatThrownBy(() -> policy.verify(other)).isInstanceOfSatisfying(StartTokenPolicy.Refused.class,
                e -> assertThat(e.status()).isEqualTo(403));
        assertThat(register.refusals).containsExactly("AZP_NOT_ALLOWED");
    }

    @Test
    void aTokenLivingLongerThanTheCeilingIsRefused() {
        var long900 = new Facts("j-8", "u-satish", "payments-bff-svc", "bank-a", "C-1001", NOW, NOW.plusSeconds(900), null, null);
        assertThatThrownBy(() -> policy.verify(long900)).isInstanceOfSatisfying(StartTokenPolicy.Refused.class,
                e -> assertThat(e.status()).isEqualTo(401));
        assertThat(register.refusals).containsExactly("LIFETIME_ABOVE_CEILING");
    }

    @Test
    void aTokenWithoutJtiIsRefusedBecauseItCannotBeMarkedUsed() {
        var noJti = new Facts(null, "u-satish", "payments-bff-svc", "bank-a", "C-1001", NOW, NOW.plusSeconds(60), null, null);
        assertThatThrownBy(() -> policy.verify(noJti)).isInstanceOf(StartTokenPolicy.Refused.class);
    }
}
