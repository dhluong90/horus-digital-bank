package com.horus.bap.payments.application.service;

import com.horus.bap.commons.money.Money;
import com.horus.bap.payments.application.port.out.DeviceBindings;
import com.horus.bap.payments.config.M4Properties;
import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.util.Optional;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

/**
 * The server-side step-up rule of a payment, run for an action that follows it: a recall request on the amount of the recalled
 * payment (D-139). Step-up is required when the amount
 * is at or above the payment type's signature floor, or while the customer's device is inside the new-device cooling-off (D-104).
 * A device the rule cannot read, or no device at all while the cooling-off is on, counts as new: the safe side.
 */
public class StepUpRule {

    private static final Logger LOG = LoggerFactory.getLogger(StepUpRule.class);

    private final OrderV2Policy policy;
    private final DeviceBindings devices;
    private final Clock clock;
    private final M4Properties.StepUpRule props;

    public StepUpRule(OrderV2Policy policy, DeviceBindings devices, Clock clock, M4Properties.StepUpRule props) {
        this.policy = policy;
        this.devices = devices;
        this.clock = clock;
        this.props = props;
    }

    /** @param deviceId the device the customer is using, from the signed-in session; null or blank when the session names none */
    public boolean required(String tenantId, String partyId, String paymentType, Money amount, String deviceId) {
        return policy.signatureRequired(paymentType, amount) || inCoolingOff(tenantId, partyId, deviceId);
    }

    private boolean inCoolingOff(String tenantId, String partyId, String deviceId) {
        if (!props.coolingOffEnabled()) {
            return false;
        }
        if (deviceId == null || deviceId.isBlank()) {
            return true;
        }
        Instant now = clock.instant();
        Optional<Instant> bound;
        try {
            bound = devices.activatedAt(tenantId, partyId, deviceId);
        } catch (DeviceBindings.Unavailable e) {
            LOG.warn("device facts unavailable, the step-up rule asks for step-up: {}", e.getMessage());
            return true;
        }
        Instant activated = bound.map(at -> at.isAfter(now) ? now : at).orElse(now);
        return Duration.between(activated, now).compareTo(Duration.ofHours(props.coolingOffHours())) < 0;
    }
}
