package com.horus.bap.payments.application.service;

import com.horus.bap.payments.application.port.in.ControlGate;
import com.horus.bap.payments.application.port.out.ControlStore;
import com.horus.bap.payments.application.port.out.KillSwitchStore;
import com.horus.bap.payments.domain.model.PaymentBlock;
import com.horus.bap.payments.domain.model.PaymentControl;
import java.time.Instant;
import java.util.List;
import java.util.Optional;

/**
 * Reads the three stops in the order that matters: the kill switch of the payment type (everyone), the customer's own freeze,
 * then an operator block. A block stops payments at once and stays until its second operator approves it or it is lifted; one
 * that lapsed unapproved, or was lifted, stops no one.
 * The wording never names the control, so a customer being coached by a scammer learns nothing.
 */
public class ControlGateService implements ControlGate {

    public static final String PAYMENT_TYPE_SUSPENDED = "PAYMENT_TYPE_SUSPENDED";
    public static final String DIGITAL_PAYMENTS_FROZEN = "DIGITAL_PAYMENTS_FROZEN";
    public static final String PAYMENT_BLOCKED = "PAYMENT_BLOCKED";

    private final ControlStore controls;
    private final KillSwitchStore switches;
    private final SwitchTypes types;

    public ControlGateService(ControlStore controls, KillSwitchStore switches, SwitchTypes types) {
        this.controls = controls;
        this.switches = switches;
        this.types = types;
    }

    @Override
    public Optional<Refusal> refusal(String tenantId, String partyId, String paymentType) {
        if (types.stops(switches.listSwitches(tenantId), paymentType)) {
            return Optional.of(new Refusal(PAYMENT_TYPE_SUSPENDED, "This payment type is not available right now. Nothing was sent."));
        }
        if (controls.findControl(tenantId, partyId).map(PaymentControl::killSwitch).orElse(false)) {
            return Optional.of(new Refusal(DIGITAL_PAYMENTS_FROZEN, "Payments are switched off on this account. Nothing was sent."));
        }
        List<PaymentBlock> candidates = controls.findEffectiveCandidateBlocks(tenantId, partyId).stream()
            .filter(b -> types.covers(b, partyId, paymentType)).toList();
        if (candidates.isEmpty()) {
            return Optional.empty();
        }
        Instant now = controls.now(); // the clock that set the end of the block, whatever this replica's clock says
        boolean blocked = candidates.stream().anyMatch(b -> b.isEffectiveAt(now));
        if (blocked) {
            return Optional.of(new Refusal(PAYMENT_BLOCKED, "This payment cannot be made right now. Nothing was sent."));
        }
        return Optional.empty();
    }
}
