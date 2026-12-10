package com.horus.bap.paymenthubacl.adapter.out.simulated;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import com.horus.bap.paymenthubacl.application.port.out.PaymentHubBackend.AlreadyRegistered;
import com.horus.bap.paymenthubacl.application.port.out.PaymentHubBackend.NotOwned;
import com.horus.bap.paymenthubacl.application.port.out.PaymentHubBackend.ProxyRegistrationRequest;
import com.horus.bap.paymenthubacl.application.port.out.PaymentHubBackend.Registered;
import com.horus.bap.paymenthubacl.application.port.out.PaymentHubBackend.RegisteredAtOtherBank;
import com.horus.bap.paymenthubacl.application.port.out.PaymentHubBackend.RegistrationNotFound;
import com.horus.bap.paymenthubacl.application.port.out.PaymentHubBackend.Removed;
import java.time.Clock;
import java.time.Instant;
import java.time.ZoneOffset;
import java.util.List;
import org.junit.jupiter.api.Test;

/** The live PayNow directory of the simulated hub (#346), with the shipped seed. */
class SimulatedProxyDirectoryTest {

    static final List<SimulatedHubProperties.Proxy> SEED = List.of(
            new SimulatedHubProperties.Proxy("MOBILE", "+6591112222", "T** W** M***", "DBSSSGSG"),
            new SimulatedHubProperties.Proxy("UEN", "201912345K", "H**** C**** P** L**", "UOVBSGSG"),
            new SimulatedHubProperties.Proxy("NRIC", "S1234567D", "L** K** H**", "UOVBSGSG"));

    final SimulatedProxyDirectory directory = new SimulatedProxyDirectory(SEED, "HORUSSGSG",
            Clock.fixed(Instant.parse("2026-12-09T02:00:00Z"), ZoneOffset.UTC));

    static ProxyRegistrationRequest satishMobile() {
        return new ProxyRegistrationRequest("MOBILE", "+6591234567", "C-1001", "100-200001-1", "Satish Kumar");
    }

    @Test
    void satishRegistersHisMobileAndTheDirectoryResolvesItToHim() {
        assertThat(directory.lookup("bank-a", "MOBILE", "+6591234567")).isEmpty();

        var outcome = directory.register("bank-a", satishMobile());

        assertThat(outcome).isInstanceOf(Registered.class);
        var reg = ((Registered) outcome).registration();
        assertThat(reg.registrationId()).startsWith("prx");
        assertThat(reg.maskedName()).isEqualTo("S***** K****");
        assertThat(directory.lookup("bank-a", "MOBILE", "+65 9123 4567")).hasValueSatisfying(e -> {
            assertThat(e.maskedName()).isEqualTo("S***** K****");
            assertThat(e.bankCode()).isEqualTo("HORUSSGSG");
        });
        assertThat(directory.registrations("bank-a", "C-1001")).containsExactly(reg);
        assertThat(directory.registrations("bank-a", "C-1002")).isEmpty();
    }

    @Test
    void aSecondRegistrationAtThisBankIsAlreadyRegisteredAndOneHeldElsewhereIsAtAnotherBank() {
        directory.register("bank-a", satishMobile());

        assertThat(directory.register("bank-a", new ProxyRegistrationRequest("MOBILE", "+6591234567", "C-1002", "100-200002-9",
                "Lim Wei"))).isInstanceOf(AlreadyRegistered.class);
        assertThat(directory.register("bank-a", new ProxyRegistrationRequest("MOBILE", "+6591112222", "C-1001", "100-200001-1",
                "Satish Kumar"))).isInstanceOf(RegisteredAtOtherBank.class);
        assertThat(directory.register("bank-a", new ProxyRegistrationRequest("NRIC", "s1234567d", "C-1001", "100-200001-1",
                "Satish Kumar"))).isInstanceOf(RegisteredAtOtherBank.class);
    }

    @Test
    void onlyTheOwnerRemovesAndTheLookupThenFindsNothing() {
        String id = ((Registered) directory.register("bank-a", satishMobile())).registration().registrationId();

        assertThat(directory.remove("bank-a", id, "C-1002")).isInstanceOf(NotOwned.class);
        assertThat(directory.lookup("bank-a", "MOBILE", "+6591234567")).isPresent();

        assertThat(directory.remove("bank-a", id, "C-1001")).isInstanceOf(Removed.class);
        assertThat(directory.lookup("bank-a", "MOBILE", "+6591234567")).isEmpty();
        assertThat(directory.registrations("bank-a", "C-1001")).isEmpty();
        assertThat(directory.remove("bank-a", id, "C-1001")).isInstanceOf(RegistrationNotFound.class);
    }

    @Test
    void theSeedHasAnNricEntryBesidesTheMobileAndUen() {
        assertThat(directory.lookup("bank-a", "NRIC", "S1234567D")).hasValueSatisfying(e -> assertThat(e.bankCode()).isEqualTo("UOVBSGSG"));
        assertThat(directory.lookup("bank-a", "MOBILE", "+6591112222")).isPresent();
        assertThat(directory.lookup("bank-a", "UEN", "201912345K")).isPresent();
    }

    @Test
    void aRenameChangesTheNextLookupAndAResetRestoresTheSeed() {
        assertThat(directory.set("bank-a", "MOBILE", "+6591112222", "T** W** L***", null)).isFalse();
        assertThat(directory.lookup("bank-a", "MOBILE", "+6591112222"))
                .hasValueSatisfying(e -> {
                    assertThat(e.maskedName()).isEqualTo("T** W** L***");
                    assertThat(e.bankCode()).isEqualTo("DBSSSGSG");
                });
        assertThat(directory.set("bank-a", "VPA", "meena@okaxis", "M**** R***", "ICICINBB")).isTrue();
        assertThatThrownBy(() -> directory.set("bank-a", "MOBILE", "+6590000000", "X***", null))
                .isInstanceOf(IllegalArgumentException.class);

        directory.reset("bank-a");

        assertThat(directory.lookup("bank-a", "MOBILE", "+6591112222")).hasValueSatisfying(e ->
                assertThat(e.maskedName()).isEqualTo("T** W** M***"));
        assertThat(directory.lookup("bank-a", "VPA", "meena@okaxis")).isEmpty();
    }

    @Test
    void tenantsHaveTheirOwnDirectory() {
        directory.register("bank-a", satishMobile());

        assertThat(directory.lookup("bank-b", "MOBILE", "+6591234567")).isEmpty();
    }

    @Test
    void theMaskKeepsTheFirstLetterOfEachWord() {
        assertThat(SimulatedProxyDirectory.mask("  tan  mei ling ")).isEqualTo("T** M** L***");
    }
}
