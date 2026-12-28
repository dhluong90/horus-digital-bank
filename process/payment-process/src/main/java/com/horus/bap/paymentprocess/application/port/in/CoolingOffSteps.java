package com.horus.bap.paymentprocess.application.port.in;

import com.horus.bap.commons.money.Money;
import java.time.Instant;

/** Application steps of the new-device cooling-off in the {@code payment-order} process (#302). */
public interface CoolingOffSteps {

    /**
     * What the {@code pay-cooling-off} rule set needs. When the feature is off {@code enabled} is false, the device is old and the
     * total is zero, so the rule set allows. {@code opensAt} is the end of the period, null when the feature is off.
     */
    record Facts(boolean enabled, long deviceAgeHours, int coolingOffHours, boolean ownAccount, boolean newPayee, Money totalDuring,
                 Money maxTotal, Instant activatedAt, Instant opensAt) {
    }

    /**
     * Reads the device binding and the customer's total since it. A device that is unknown, revoked, or not named
     * counts as bound now, so the cooling-off applies in full: this check fails closed. An iam that cannot answer fails the step.
     *
     * @param approvedAhead the payment runs on its day under an approval stored when it, or its plan, was made (D-122). The device was judged
     *                      then, so it counts as old and is not read. Only the process sets it, from its own record.
     */
    Facts facts(String tenantId, String paymentId, String customerId, String deviceId, String paymentType, boolean newPayee,
                Money amount, boolean approvedAhead);

    /**
     * Whether the cooling-off of this device is over, so it may confirm a payment another device started (#716). A device that is not named, not
     * known or no longer active counts as bound now. Always true when the feature is off.
     *
     * @throws com.horus.bap.paymentprocess.application.port.out.DownstreamUnavailableException when iam cannot answer
     */
    boolean settled(String tenantId, String customerId, String deviceId);

    /** Keeps when payments open again on the case the cooling-off refused, for the customer to be told. */
    void recordOpensAt(String tenantId, String paymentId, Instant opensAt);
}
