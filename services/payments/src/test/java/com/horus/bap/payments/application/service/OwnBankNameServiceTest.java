package com.horus.bap.payments.application.service;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

import com.horus.bap.payments.application.port.in.OwnBankNameUseCase.HolderName;
import com.horus.bap.payments.application.port.in.OwnBankNameUseCase.KnownAs;
import com.horus.bap.payments.application.port.in.ProxyLookupUseCase;
import com.horus.bap.payments.application.port.out.CoreAccounts;
import com.horus.bap.payments.application.port.out.CoreAccounts.CoreUnavailable;
import com.horus.bap.payments.application.port.out.OwnBankNameChecks;
import com.horus.bap.payments.domain.model.AccountHolder;
import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.time.ZoneOffset;
import java.util.List;
import java.util.Optional;
import java.util.Set;
import org.junit.jupiter.api.Test;

/** Satish Kumar pays Rohan Nair's everyday account 100-300001-5 at Harbour Bank (#370). */
class OwnBankNameServiceTest {

    private static final String ROHAN = "100-300001-5";

    private static final Instant NOW = Instant.parse("2026-12-28T02:00:00Z");

    private final OwnBankNameChecks checks = mock(OwnBankNameChecks.class);
    private final CoreAccounts core = mock(CoreAccounts.class);
    private final ProxyLookupUseCase lookups = mock(ProxyLookupUseCase.class);
    private final OwnBankNameService service = new OwnBankNameService(core, lookups,
        new OwnBankNamePolicy(Set.of("ACTIVE"), Set.of("CREDIT_BLOCKED")), checks, Duration.ofMinutes(10), Clock.fixed(NOW, ZoneOffset.UTC));

    private void core(String id, String name, String status, String... restrictions) {
        when(core.holder("bank-a", id)).thenReturn(Optional.of(new AccountHolder(id, name, status, List.of(restrictions))));
    }

    @Test
    void anActiveAccountShowsItsHoldersNameAndSpendsOneLookup() {
        core(ROHAN, "Rohan Nair", "ACTIVE");

        HolderName name = service.holderName("bank-a", "C-1001", ROHAN);

        assertThat(name.holderName()).isEqualTo("Rohan N***");
        assertThat(name.accountId()).isEqualTo(ROHAN);
        verify(lookups).spendLookupBudget("bank-a", "C-1001");
    }

    @Test
    void anUnknownClosedBlockedOrNamelessAccountIsRefusedTheSameWay() {
        when(core.holder("bank-a", "100-999999-9")).thenReturn(Optional.empty());
        core("100-300009-0", "Old Account Holder", "CLOSED");
        core("100-300010-8", "Blocked Holder", "ACTIVE", "CREDIT_BLOCKED");
        core("100-300011-6", " ", "ACTIVE");
        core("100-300012-4", null, "ACTIVE");

        for (String id : List.of("100-999999-9", "100-300009-0", "100-300010-8", "100-300011-6", "100-300012-4")) {
            assertThatThrownBy(() -> service.holderName("bank-a", "C-1001", id))
                .isExactlyInstanceOf(OwnBankNameUnavailable.class)
                .hasMessage("No name can be shown for this account.");
        }
    }

    @Test
    void aDebitBlockOnlyDoesNotHideTheNameBecauseTheAccountCanStillBePaid() {
        core(ROHAN, "Rohan Nair", "ACTIVE", "DEBIT_BLOCKED");
        assertThat(service.holderName("bank-a", "C-1001", ROHAN).holderName()).isEqualTo("Rohan N***");
    }

    @Test
    void anExhaustedBudgetStopsTheReadBeforeTheCoreIsAsked() {
        org.mockito.Mockito.doThrow(new ProxyLookupRateLimited(40)).when(lookups).spendLookupBudget("bank-a", "C-1001");

        assertThatThrownBy(() -> service.holderName("bank-a", "C-1001", ROHAN)).isInstanceOf(ProxyLookupRateLimited.class);
        verify(core, never()).holder(anyString(), anyString());
    }

    @Test
    void aCoreThatCannotAnswerIsNotTurnedIntoARefusal() {
        when(core.holder("bank-a", ROHAN)).thenThrow(new CoreUnavailable("core-acl did not answer", null));
        assertThatThrownBy(() -> service.holderName("bank-a", "C-1001", ROHAN)).isInstanceOf(CoreUnavailable.class);
    }

    @Test
    void theNameNeverAppearsInThePrintedFormOfTheAnswerOrTheHolder() {
        AccountHolder holder = new AccountHolder(ROHAN, "Rohan Nair", "ACTIVE", List.of());
        assertThat(holder.toString()).doesNotContain("Rohan");
        assertThat(new HolderName(ROHAN, "Rohan Nair").toString()).doesNotContain("Rohan");
    }

    @Test
    void theCheckKeepsTheFullNameForThisCustomerAndAccount() {
        core(ROHAN, "Rohan Nair", "ACTIVE");
        service.holderName("bank-a", "C-1001", ROHAN);
        verify(checks).save("bank-a", "C-1001", ROHAN, "Rohan Nair", NOW, NOW.plus(Duration.ofMinutes(10)));
    }

    @Test
    void theRegisteredNameComesFromTheCheckAndWithoutOneOnlyAKnownPayeeIsReadFresh() {
        core(ROHAN, "Rohan Nair", "ACTIVE");
        when(checks.validName("bank-a", "C-1001", ROHAN, NOW)).thenReturn(Optional.of("Rohan Nair"));
        assertThat(service.registeredName("bank-a", "C-1001", ROHAN, null).registeredName()).isEqualTo("Rohan Nair");
        verify(core, never()).holder(anyString(), anyString());

        assertThatThrownBy(() -> service.registeredName("bank-a", "C-2002", ROHAN, null)).isInstanceOf(NameCheckRequired.class);
        assertThat(service.registeredName("bank-a", "C-2002", ROHAN, KnownAs.SAVED_PAYEE).registeredName()).isEqualTo("Rohan Nair");
    }

    @Test
    void aKnownPayeeWhoseAccountIsClosedIsRefusedAndACoreThatIsDownIsNot() {
        core("100-300009-0", "Old Account Holder", "CLOSED");
        assertThatThrownBy(() -> service.registeredName("bank-a", "C-1001", "100-300009-0", KnownAs.SAVED_PAYEE)).isInstanceOf(OwnBankNameUnavailable.class);
        when(core.holder("bank-a", ROHAN)).thenThrow(new CoreUnavailable("core-acl did not answer", null));
        assertThatThrownBy(() -> service.registeredName("bank-a", "C-1001", ROHAN, KnownAs.SAVED_PAYEE)).isInstanceOf(CoreUnavailable.class);
    }

    @Test
    void aReadForAKnownPayeeCountsAgainstTheTenantAndStopsBeforeTheCore() {
        org.mockito.Mockito.doThrow(new ProxyLookupRateLimited(40)).when(lookups).spendKnownPayeeRead("bank-a", KnownAs.SAVED_PAYEE);
        assertThatThrownBy(() -> service.registeredName("bank-a", "C-1001", ROHAN, KnownAs.SAVED_PAYEE)).isInstanceOf(ProxyLookupRateLimited.class);
        verify(core, never()).holder(anyString(), anyString());

        assertThatThrownBy(() -> service.registeredName("bank-a", "C-1001", ROHAN, null)).isInstanceOf(NameCheckRequired.class);
        verify(lookups, org.mockito.Mockito.times(1)).spendKnownPayeeRead("bank-a", KnownAs.SAVED_PAYEE);
    }
}
