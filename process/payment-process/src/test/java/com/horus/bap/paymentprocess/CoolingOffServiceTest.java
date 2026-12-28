package com.horus.bap.paymentprocess;

import static org.assertj.core.api.Assertions.assertThat;

import com.horus.bap.commons.money.Money;
import com.horus.bap.paymentprocess.application.port.in.CoolingOffSteps.Facts;
import com.horus.bap.paymentprocess.application.port.out.CaseStore;
import com.horus.bap.paymentprocess.application.port.out.DeviceGateway;
import com.horus.bap.paymentprocess.application.service.CoolingOffService;
import com.horus.bap.paymentprocess.domain.model.CreditorKind;
import com.horus.bap.paymentprocess.domain.model.PaymentCase;
import com.horus.bap.paymentprocess.domain.model.PaymentTypeCatalog;
import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.time.ZoneOffset;
import java.util.Collection;
import java.util.Map;
import java.util.Optional;
import org.junit.jupiter.api.Test;

/** The facts the pay-cooling-off rule set reads (#302). In-memory fakes, a fixed clock. */
class CoolingOffServiceTest {

    private static final Instant NOW = Instant.parse("2026-12-12T08:42:00Z");
    private static final Clock CLOCK = Clock.fixed(NOW, ZoneOffset.UTC);
    private static final Money MAX = Money.ofMinor("SGD", 20_000);
    private static final PaymentTypeCatalog TYPES = new PaymentTypeCatalog(Map.of(
            "INTERNAL_TRANSFER", new PaymentTypeCatalog.Settings("ON_US_ACCOUNT", CreditorKind.OWN_ACCOUNT),
            "SG_FAST_ACCOUNT", new PaymentTypeCatalog.Settings("FAST_ACCOUNT", CreditorKind.OTHER_BANK_ACCOUNT)));

    /** A store that only knows the total of earlier payments and remembers what it was asked. */
    private static final class TotalsOnly implements CaseStore {
        Money earlier = Money.zero("SGD");
        Instant sinceSeen;
        Collection<String> exemptSeen;

        @Override
        public Money liveTotalSince(String tenantId, String customerId, String currency, Instant since, Collection<String> exempt,
                                    String excludePaymentId) {
            sinceSeen = since;
            exemptSeen = exempt;
            return earlier;
        }

        @Override
        public int countSince(String tenantId, String customerId, Instant since, Collection<String> exempt, String excludePaymentId) {
            throw new UnsupportedOperationException();
        }

        @Override
        public void insert(PaymentCase paymentCase) {
            throw new UnsupportedOperationException();
        }

        @Override
        public Optional<PaymentCase> find(String tenantId, String paymentId) {
            throw new UnsupportedOperationException();
        }

        @Override
        public void update(PaymentCase paymentCase) {
            throw new UnsupportedOperationException();
        }

        @Override
        public void changeAmount(String tenantId, String paymentId, Money amount) {
            throw new UnsupportedOperationException();
        }

        @Override
        public void setInstanceId(String tenantId, String paymentId, String instanceId) {
            throw new UnsupportedOperationException();
        }
    }

    private Optional<DeviceGateway.DeviceFacts> device = Optional.empty();
    private final TotalsOnly store = new TotalsOnly();
    private final DeviceGateway iam = (tenant, party, id) -> device;

    private CoolingOffService service(boolean enabled) {
        return new CoolingOffService(iam, store, TYPES, CLOCK, enabled, 12, MAX);
    }

    private static DeviceGateway.DeviceFacts bound(Duration ago) {
        return new DeviceGateway.DeviceFacts("dev_1", "ACTIVE", NOW.minus(ago));
    }

    private Facts thirdParty(String device, long minor) {
        return service(true).facts("bank-a", "p1", "C-1001", device, "SG_FAST_ACCOUNT", false, Money.ofMinor("SGD", minor), false);
    }

    @Test
    void CO_302_aDeviceBoundTwoHoursAgoHasAgeTwoAndOpensTenHoursLater() {
        device = Optional.of(bound(Duration.ofHours(2)));
        Facts f = thirdParty("dev_1", 50_000);
        assertThat(f.deviceAgeHours()).isEqualTo(2);
        assertThat(f.opensAt()).isEqualTo(NOW.plus(Duration.ofHours(10)));
        assertThat(f.totalDuring()).isEqualTo(Money.ofMinor("SGD", 50_000));
    }

    @Test
    void CO_302_theTotalCountsEarlierPaymentsSinceTheBindingAndNotOwnAccountOnes() {
        device = Optional.of(bound(Duration.ofHours(5)));
        store.earlier = Money.ofMinor("SGD", 15_000);
        Facts f = thirdParty("dev_1", 10_000);
        assertThat(f.totalDuring()).isEqualTo(Money.ofMinor("SGD", 25_000));
        assertThat(store.sinceSeen).isEqualTo(NOW.minus(Duration.ofHours(5)));
        assertThat(store.exemptSeen).containsExactly("INTERNAL_TRANSFER");
    }

    @Test
    void CO_302_anOwnAccountPaymentIsFlaggedExemptAndSumsNothing() {
        device = Optional.of(bound(Duration.ofHours(1)));
        store.earlier = Money.ofMinor("SGD", 99_999);
        Facts f = service(true).facts("bank-a", "p3", "C-1001", "dev_1", "INTERNAL_TRANSFER", false, Money.ofMinor("SGD", 500_000),
                false);
        assertThat(f.ownAccount()).isTrue();
        assertThat(f.totalDuring().isZero()).isTrue();
    }

    @Test
    void CO_302_noDeviceNamedARevokedOneOrAnUnknownOneCountsAsBoundNow() {
        Facts none = thirdParty(null, 100);
        assertThat(none.deviceAgeHours()).isZero();
        assertThat(none.opensAt()).isEqualTo(NOW.plus(Duration.ofHours(12)));
        device = Optional.of(new DeviceGateway.DeviceFacts("dev_1", "REVOKED", NOW.minus(Duration.ofDays(9))));
        assertThat(thirdParty("dev_1", 100).deviceAgeHours()).isZero();
        device = Optional.empty();
        assertThat(thirdParty("dev_x", 100).deviceAgeHours()).isZero();
    }

    @Test
    void CO_302_anActivationTimeInTheFutureIsNotTrusted() {
        device = Optional.of(new DeviceGateway.DeviceFacts("dev_1", "ACTIVE", NOW.plus(Duration.ofHours(3))));
        Facts f = thirdParty("dev_1", 100);
        assertThat(f.deviceAgeHours()).isZero();
        assertThat(f.opensAt()).isEqualTo(NOW.plus(Duration.ofHours(12)));
    }

    /** #716: another device may confirm a waiting payment only when its twelve hours are over. */
    @Test
    void aDeviceIsSettledOnlyWhenItsCoolingOffIsOver() {
        assertThat(service(true).settled("bank-a", "C-1001", null)).isFalse();
        assertThat(service(true).settled("bank-a", "C-1001", "dev_unknown")).isFalse();
        device = Optional.of(bound(Duration.ofHours(12).minusSeconds(1)));
        assertThat(service(true).settled("bank-a", "C-1001", "dev_1")).isFalse();
        device = Optional.of(bound(Duration.ofHours(12)));
        assertThat(service(true).settled("bank-a", "C-1001", "dev_1")).isTrue();
        device = Optional.of(new DeviceGateway.DeviceFacts("dev_1", "REVOKED", NOW.minus(Duration.ofDays(9))));
        assertThat(service(true).settled("bank-a", "C-1001", "dev_1")).isFalse();
        assertThat(service(false).settled("bank-a", "C-1001", null)).isTrue();
    }

    @Test
    void CO_302_withTheFeatureOffNoRowCanMatchAndIamIsNotAsked() {
        DeviceGateway failing = (t, p, d) -> {
            throw new AssertionError("iam must not be called");
        };
        Facts f = new CoolingOffService(failing, store, TYPES, CLOCK, false, 12, MAX).facts("bank-a", "p6", "C-1001", "dev_1",
                "SG_FAST_ACCOUNT", true, Money.ofMinor("SGD", 900_000), false);
        assertThat(f.enabled()).isFalse();
        assertThat(f.deviceAgeHours()).isGreaterThan(1_000);
        assertThat(f.totalDuring().isZero()).isTrue();
    }

    /** D-122: on its day an approved payment has no device; the approval given with the device present stands. */
    @Test
    void aPaymentApprovedAheadIsNotHeldForItsDeviceAndIamIsNotAsked() {
        DeviceGateway failing = (t, p, d) -> {
            throw new AssertionError("iam must not be called");
        };
        Facts f = new CoolingOffService(failing, store, TYPES, CLOCK, true, 12, MAX).facts("bank-a", "p7", "C-1001", null,
                "SG_FAST_ACCOUNT", true, Money.ofMinor("SGD", 50_000), true);
        assertThat(f.deviceAgeHours()).isGreaterThan(1_000);
        assertThat(f.newPayee()).isTrue();
        assertThat(f.opensAt()).isNull();
    }
}
