package com.horus.bap.paymentprocess.application.service;

import static org.assertj.core.api.Assertions.assertThat;

import com.horus.bap.commons.money.Money;
import com.horus.bap.paymentprocess.application.port.out.AccountFactsGateway;
import com.horus.bap.paymentprocess.application.port.out.AccountFactsGateway.AccountFacts;
import com.horus.bap.paymentprocess.application.port.out.CustomerGateway;
import com.horus.bap.paymentprocess.application.port.out.ScreeningPort;
import com.horus.bap.paymentprocess.application.port.out.ScreeningPort.ScreeningDecision;
import java.util.List;
import java.util.Optional;
import java.util.Set;
import java.util.concurrent.atomic.AtomicInteger;
import org.junit.jupiter.api.Test;

/** #309 D4, D-110: a credit to the payer's own account is not screened; every other creditor still is. */
class ScreeningServiceTest {

    private final AtomicInteger screened = new AtomicInteger();
    private final ScreeningPort port = (tenant, key, request) -> {
        screened.incrementAndGet();
        return new ScreeningDecision(ScreeningPort.ScreeningStatus.CLEAR, "scr-1", null, 0, null, null, null);
    };

    private static final String SAVINGS = "100-200002-9";
    private static final String EVERYDAY = "100-200001-1";

    private AccountFactsGateway owner = (t, id) -> Optional.of(new AccountFacts(id, "C-1001", "SGD", "ACTIVE", "SAVINGS", List.of()));
    private boolean partyActive = true;
    private String mandate = "SINGLE";

    private CustomerGateway customers() {
        CustomerGateway c = org.mockito.Mockito.mock(CustomerGateway.class);
        org.mockito.Mockito.when(c.partyFacts(org.mockito.ArgumentMatchers.any(), org.mockito.ArgumentMatchers.any()))
                .thenAnswer(i -> Optional.of(new CustomerGateway.PartyFacts("C-1001", "Satish Kumar", partyActive ? "ACTIVE" : "SUSPENDED",
                        "CURRENT", "PRESTIGE", false, "PWA")));
        org.mockito.Mockito.when(c.accountRelationship(org.mockito.ArgumentMatchers.any(), org.mockito.ArgumentMatchers.any(),
                org.mockito.ArgumentMatchers.any())).thenAnswer(i -> new CustomerGateway.AccountRelationship("C-1001", i.getArgument(2),
                        true, "OWNER", mandate, true));
        return c;
    }

    private String bankCode = "";

    private ScreeningService.Answer screen(String creditorAccountId, String name) {
        return new ScreeningService(port, owner, customers(), Set.of("EVERYDAY", "SAVINGS"))
                .screen("bank-a", "pmt_1", EVERYDAY, creditorAccountId, bankCode, "C-1001", name, Money.ofMinor("SGD", 100));
    }

    @Test
    void satishMovingS$1ToHisOwnSavingsIsExemptAndNotScreened() {
        assertThat(screen(SAVINGS, "").status()).isEqualTo("EXEMPT_OWN_ACCOUNT");
        assertThat(screened).hasValue(0);
    }

    @Test
    void aThirdPartyAccountAtTheSameBankIsStillScreened() {
        owner = (t, id) -> Optional.of(new AccountFacts(id, "C-2002", "SGD", "ACTIVE", "SAVINGS", List.of()));
        assertThat(screen("100-300001-4", "Lim Mei Ling").status()).isEqualTo("CLEAR");
        assertThat(screened).hasValue(1);
    }

    @Test
    void anOtherBankPaymentWithNoAccountHereIsStillScreened() {
        assertThat(screen("", "Lim Mei Ling").status()).isEqualTo("CLEAR");
        assertThat(screened).hasValue(1);
    }

    @Test
    void whenPaymentsCannotSayWhoOwnsTheAccountTheCreditorIsScreened() {
        owner = (t, id) -> {
            throw new IllegalStateException("payments down");
        };
        assertThat(screen(SAVINGS, "Satish Kumar").status()).isEqualTo("CLEAR");
        assertThat(screened).hasValue(1);
    }

    @Test
    void aJointAccountIsScreenedBecauseTheHoldersCannotBeProvenIdentical() {
        mandate = "JOINT_ANY";
        assertThat(screen(SAVINGS, "Satish Kumar").status()).isEqualTo("CLEAR");
        assertThat(screened).hasValue(1);
    }

    @Test
    void aProductNotOnThePersonalListIsScreened() {
        owner = (t, id) -> Optional.of(new AccountFacts(id, "C-1001", "SGD", "ACTIVE", "ESCROW", List.of()));
        assertThat(screen(SAVINGS, "Satish Kumar").status()).isEqualTo("CLEAR");
        assertThat(screened).hasValue(1);
    }

    @Test
    void aCustomerWhoIsNotActiveIsScreened() {
        partyActive = false;
        assertThat(screen(SAVINGS, "Satish Kumar").status()).isEqualTo("CLEAR");
        assertThat(screened).hasValue(1);
    }

    @Test
    void anAccountNumberAtAnotherBankIsNeverTakenForAnOwnAccount() {
        bankCode = "DBSSSGSG";
        assertThat(screen(SAVINGS, "Lim Mei Ling").status()).isEqualTo("CLEAR");
        assertThat(screened).hasValue(1);
    }
}
