package com.horus.bap.paymentprocess.application.service;

import com.horus.bap.commons.money.Money;
import com.horus.bap.paymentprocess.application.port.in.CoolingOffSteps;
import com.horus.bap.paymentprocess.application.port.out.CaseStore;
import com.horus.bap.paymentprocess.application.port.out.DeviceGateway;
import com.horus.bap.paymentprocess.application.port.out.DeviceGateway.DeviceFacts;
import com.horus.bap.paymentprocess.domain.model.PaymentTypeCatalog;
import java.time.Clock;
import java.time.Duration;
import java.time.Instant;

/** Gathers the facts the cooling-off rule set decides on: how long the device has been bound and what the customer paid since. */
public class CoolingOffService implements CoolingOffSteps {

    /** The age reported when the feature is off, far above any period, so no row of the new-device rule can match. */
    private static final long OLD_ENOUGH_HOURS = 100_000;

    private final DeviceGateway devices;
    private final CaseStore cases;
    private final PaymentTypeCatalog types;
    private final Clock clock;
    private final boolean enabled;
    private final int coolingOffHours;
    private final Money maxTotal;

    public CoolingOffService(DeviceGateway devices, CaseStore cases, PaymentTypeCatalog types, Clock clock, boolean enabled,
                             int coolingOffHours, Money maxTotal) {
        this.devices = devices;
        this.cases = cases;
        this.types = types;
        this.clock = clock;
        this.enabled = enabled;
        this.coolingOffHours = coolingOffHours;
        this.maxTotal = maxTotal;
    }

    @Override
    public Facts facts(String tenantId, String paymentId, String customerId, String deviceId, String paymentType, boolean newPayee,
                       Money amount, boolean approvedAhead) {
        Money zero = Money.zero(maxTotal.currency().getCurrencyCode());
        boolean own = types.ownAccountTypes().contains(paymentType);
        if (!enabled) {
            return new Facts(false, OLD_ENOUGH_HOURS, coolingOffHours, own, newPayee, zero, maxTotal, null, null);
        }
        if (approvedAhead) {
            return new Facts(true, OLD_ENOUGH_HOURS, coolingOffHours, own, newPayee, zero, maxTotal, null, null);
        }
        Instant now = clock.instant();
        Instant activatedAt = activatedAt(tenantId, customerId, deviceId, now);
        long ageHours = Math.max(0, Duration.between(activatedAt, now).toHours());
        Instant opensAt = activatedAt.plus(Duration.ofHours(coolingOffHours));
        Money total = amount;
        if (own) {
            // An own-account payment is exempt, and the rule set allows it first; no need to sum anything.
            total = zero;
        } else if (amount.currency().equals(maxTotal.currency())) {
            Money before = cases.liveTotalSince(tenantId, customerId, maxTotal.currency().getCurrencyCode(), activatedAt,
                    types.ownAccountTypes(), paymentId);
            total = before.plus(amount);
        }
        return new Facts(true, ageHours, coolingOffHours, own, newPayee, total, maxTotal, activatedAt, opensAt);
    }

    @Override
    public boolean settled(String tenantId, String customerId, String deviceId) {
        if (!enabled) {
            return true;
        }
        Instant now = clock.instant();
        return !activatedAt(tenantId, customerId, deviceId, now).plus(Duration.ofHours(coolingOffHours)).isAfter(now);
    }

    private Instant activatedAt(String tenantId, String customerId, String deviceId, Instant now) {
        if (deviceId == null || deviceId.isBlank()) {
            return now;
        }
        // An iam that cannot answer throws: the step fails and the payment does not go on, rather than guess a time.
        return devices.deviceFacts(tenantId, customerId, deviceId).filter(DeviceFacts::active).map(DeviceFacts::activatedAt)
                .map(at -> at.isAfter(now) ? now : at).orElse(now);
    }

    @Override
    public void recordOpensAt(String tenantId, String paymentId, Instant opensAt) {
        cases.find(tenantId, paymentId).filter(c -> !c.isFinished()).ifPresent(c -> cases.update(c.withOpensAt(opensAt)));
    }
}
