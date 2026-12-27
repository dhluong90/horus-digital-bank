package com.horus.bap.paymentprocess.application.service;

import com.horus.bap.commons.money.Money;
import com.horus.bap.paymentprocess.application.port.in.ScamSteps;
import com.horus.bap.paymentprocess.application.port.out.CallBackHoldGateway;
import com.horus.bap.paymentprocess.application.port.out.CallBackHoldGateway.Hold;
import com.horus.bap.paymentprocess.application.port.out.CallBackHolds;
import com.horus.bap.paymentprocess.application.port.out.CaseStore;
import com.horus.bap.paymentprocess.application.port.out.DeviceGateway;
import com.horus.bap.paymentprocess.application.port.out.DeviceGateway.DeviceFacts;
import com.horus.bap.paymentprocess.application.port.out.FraudGateway;
import com.horus.bap.paymentprocess.application.port.out.DownstreamUnavailableException;
import com.horus.bap.paymentprocess.application.port.out.PaymentsGateway;
import com.horus.bap.paymentprocess.application.port.out.PaymentsGateway.ProxyPayee;
import com.horus.bap.paymentprocess.application.port.out.FraudGateway.Risk;
import com.horus.bap.paymentprocess.domain.model.CallBackSchedule;
import com.horus.bap.paymentprocess.domain.model.CreditorKind;
import com.horus.bap.paymentprocess.domain.model.PaymentCase;
import com.horus.bap.paymentprocess.domain.model.PaymentTypeCatalog;
import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.util.List;

/** Gathers the facts the scam rule sets decide on and runs the call-back hold against payments (#304, D-103, D-105). */
public class ScamService implements ScamSteps {

    /** The age reported when the stage is off or the payment is to the customer's own account: far above every row of the rule set. */
    private static final long OLD_ENOUGH_HOURS = 100_000;

    /** What the service is configured with; mirrors the bank profile. */
    public record Settings(boolean enabled, int warnScore, int holdScore, int velocityWindowHours, int callBackHours, int expiryHours,
                           CallBackSchedule schedule) {
    }

    private final DeviceGateway devices;
    private final FraudGateway fraud;
    private final CallBackHoldGateway holds;
    private final CallBackHolds holdView;
    private final CaseStore cases;
    private final PaymentTypeCatalog types;
    private final PaymentsGateway payments;
    private final Clock clock;
    private final Settings settings;

    public ScamService(DeviceGateway devices, FraudGateway fraud, CallBackHoldGateway holds, CallBackHolds holdView, CaseStore cases,
                       PaymentTypeCatalog types, PaymentsGateway payments, Clock clock, Settings settings) {
        this.devices = devices;
        this.fraud = fraud;
        this.holds = holds;
        this.holdView = holdView;
        this.cases = cases;
        this.types = types;
        this.payments = payments;
        this.clock = clock;
        this.settings = settings;
    }

    @Override
    public Facts facts(String tenantId, String paymentId, String customerId, String deviceId, String paymentType, boolean newPayee,
                       String creditorAccountId, String bankCode, Money amount) {
        return facts(tenantId, paymentId, customerId, deviceId, paymentType, newPayee, creditorAccountId, bankCode, null, null, amount);
    }

    @Override
    public Facts facts(String tenantId, String paymentId, String customerId, String deviceId, String paymentType, boolean newPayee,
                       String creditorAccountId, String bankCode, String creditorName, String creditorCountry, Money amount) {
        boolean own = types.ownAccountTypes().contains(paymentType);
        if (!settings.enabled() || own) {
            return new Facts(settings.enabled(), own, false, OLD_ENOUGH_HOURS, 0, 0, false, settings.warnScore(), settings.holdScore(),
                    List.of(), clock.instant());
        }
        Instant now = clock.instant();
        long ageHours = deviceAgeHours(tenantId, customerId, deviceId, now);
        int velocity = cases.countSince(tenantId, customerId, now.minus(Duration.ofHours(settings.velocityWindowHours())),
                types.ownAccountTypes(), paymentId);
        // A fraud adapter that is down throws here: the step fails, is retried and the payment never goes on without a score.
        String key = paymentId + ":scam:assess:1";
        Risk risk = creditorCountry == null || creditorCountry.isBlank()
                ? assessPayee(tenantId, paymentId, key, customerId, paymentType, creditorAccountId, bankCode, amount)
                : fraud.assessOverseas(tenantId, key, customerId, creditorName, bankCode, creditorCountry, amount);
        return new Facts(true, false, newPayee, ageHours, velocity, risk.score(), risk.muleListed(), settings.warnScore(),
                settings.holdScore(), risk.signals(), now);
    }

    /**
     * Sends the payee as the kind it is (#717): a PayNow proxy or a scanned QR as its proxy (MOBILE, NRIC or UEN, read from payments by the
     * lookup the case holds), a biller as its code, every other payment as an account of a bank. The case, not the process variables, says
     * which: a case started on an older version of the process reads the same. A payee that cannot be read fails the step like an adapter
     * that is down. The proxy value reaches the fraud adapter and nothing else: no fact, variable or message holds it.
     */
    private Risk assessPayee(String tenantId, String paymentId, String key, String customerId, String paymentType,
                             String creditorAccountId, String bankCode, Money amount) {
        CreditorKind kind = types.find(paymentType).map(PaymentTypeCatalog.Settings::creditor).orElse(null);
        if (kind == CreditorKind.PROXY) {
            String lookupId = cases.find(tenantId, paymentId).map(PaymentCase::proxyLookupId).orElse(null);
            ProxyPayee p = lookupId == null || lookupId.isBlank() ? null : payments.proxyPayee(tenantId, lookupId.trim()).orElse(null);
            if (p == null || !tenantId.equals(p.tenantId()) || !customerId.equals(p.partyId()) || !"CONFIRMED".equals(p.status())
                    || p.scheme() == null || p.scheme().isBlank() || p.value() == null || p.value().isBlank()) {
                throw new DownstreamUnavailableException("the PayNow payee of the payment cannot be read for the fraud assessment", null);
            }
            return fraud.assessPayee(tenantId, key, customerId, p.scheme(), p.value(), blankToNull(p.bankCode()), amount);
        }
        if (kind == CreditorKind.BILLER) {
            String code = cases.find(tenantId, paymentId).map(PaymentCase::billerCode).orElse(null);
            if (code == null || code.isBlank()) {
                throw new DownstreamUnavailableException("the biller of the payment cannot be read for the fraud assessment", null);
            }
            return fraud.assessPayee(tenantId, key, customerId, "BILLER", code.trim(), null, amount);
        }
        if (creditorAccountId == null || creditorAccountId.isBlank()) {
            // An unmatched kind never goes out as an account with an empty value.
            throw new DownstreamUnavailableException("the payee of the payment cannot be read for the fraud assessment", null);
        }
        return fraud.assess(tenantId, key, customerId, creditorAccountId, bankCode, amount);
    }

    private static String blankToNull(String s) {
        return s == null || s.isBlank() ? null : s;
    }

    private long deviceAgeHours(String tenantId, String customerId, String deviceId, Instant now) {
        if (deviceId == null || deviceId.isBlank()) {
            return 0; // a device we cannot name counts as new: the check fails closed
        }
        return devices.deviceFacts(tenantId, customerId, deviceId).filter(DeviceFacts::active).map(DeviceFacts::activatedAt)
                .map(at -> Math.max(0, Duration.between(at.isAfter(now) ? now : at, now).toHours())).orElse(0L);
    }

    @Override
    public Hold openHold(String tenantId, String paymentId, String customerId, String reservationId, Money amount, int points,
                         List<String> signals, Instant now) {
        Hold hold = holds.open(tenantId, paymentId + ":scam:hold:1", paymentId, customerId, reservationId, amount,
                Math.max(0, Math.min(100, points)), signals, settings.schedule().callBackBy(now, settings.callBackHours()),
                CallBackSchedule.holdExpiresAt(now, settings.expiryHours()));
        holdView.save(tenantId, paymentId, hold);
        return hold;
    }

    @Override
    public Hold settleHold(String tenantId, String paymentId) {
        Hold hold = holds.settle(tenantId, paymentId);
        holdView.save(tenantId, paymentId, hold);
        return hold;
    }
}
