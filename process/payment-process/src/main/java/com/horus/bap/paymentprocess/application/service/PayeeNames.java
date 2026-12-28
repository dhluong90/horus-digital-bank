package com.horus.bap.paymentprocess.application.service;

import com.horus.bap.paymentprocess.application.port.in.PaymentUseCase.StartPayment;
import com.horus.bap.paymentprocess.application.port.out.CustomerGateway;
import com.horus.bap.paymentprocess.application.port.out.DownstreamUnavailableException;
import com.horus.bap.paymentprocess.application.port.out.NameCheckUnavailableException;
import com.horus.bap.paymentprocess.application.port.out.PaymentsGateway;
import com.horus.bap.paymentprocess.application.port.out.PaymentsGateway.KnownAs;
import com.horus.bap.paymentprocess.application.port.out.PaymentsGateway.OwnBankName;
import com.horus.bap.paymentprocess.application.port.out.PaymentsGateway.ProxyRegisteredName;
import com.horus.bap.paymentprocess.domain.model.ExternalCreditor;
import com.horus.bap.paymentprocess.domain.model.OverseasCreditor;
import java.text.Normalizer;
import java.time.Clock;
import java.util.Collection;
import java.util.Set;
import java.util.function.Supplier;

/**
 * The payee's full name where the bank has a name check of its own (#744): an account at this bank and a PayNow link abroad. The customer
 * saw that name masked, so nothing the client sends is read as the name. It is read once, at accept, before the case is stored and bound,
 * so screening, the scam check and the order all have the full name. No refusal or error carries it.
 */
public class PayeeNames {

    private final PaymentsGateway payments;
    private final CustomerGateway customers;
    private final Set<String> ownBankCodes;
    private final Clock clock;

    public PayeeNames(PaymentsGateway payments, CustomerGateway customers, Collection<String> ownBankCodes, Clock clock) {
        this.payments = payments;
        this.customers = customers;
        this.ownBankCodes = Set.copyOf(ownBankCodes);
        this.clock = clock;
    }

    /** True for a code of this bank, in any case, so another spelling cannot bring back a typed name. */
    public boolean ownBank(String bankCode) {
        return bankCode != null && ownBankCodes.stream().anyMatch(own -> own.equalsIgnoreCase(bankCode.trim()));
    }

    /** The creditor to store: with the holder's full name for an account at this bank, as typed for any other bank. */
    ExternalCreditor named(StartPayment c) {
        ExternalCreditor to = c.creditorAccount();
        if (!ownBank(to.bankCode())) {
            if (to.name() == null) {
                throw new PaymentFailure("VALIDATION_FAILED", "An account at another bank needs the name of its holder.");
            }
            return to;
        }
        OwnBankName answer = read(() -> payments.ownBankName(c.tenantId(), c.customerId(), to.accountNumber(), knownAs(c, to)));
        if (answer.refusal() != null) {
            throw "NAME_CHECK_REQUIRED".equals(answer.refusal())
                    ? new PaymentFailure("NAME_CHECK_REQUIRED", "This payment needs a name check that still counts.")
                    : new PaymentFailure("CREDITOR_ACCOUNT_INVALID", "This account cannot be paid.");
        }
        try {
            return ExternalCreditor.of(to.accountNumber(), to.bankCode(), storedForm(answer.name()));
        } catch (ExternalCreditor.Invalid e) {
            throw noName();
        }
    }

    /**
     * Only the bank's records say so: the payment is of a plan (the process itself starts those; a request cannot name one), or the
     * customer record holds this payee for this customer with this very account.
     */
    private KnownAs knownAs(StartPayment c, ExternalCreditor to) {
        if (c.schedule() != null && c.schedule().standingInstructionId() != null) {
            return KnownAs.PLAN;
        }
        boolean saved = c.payeeId() != null && customers.payeeFacts(c.tenantId(), c.customerId(), c.payeeId())
                .filter(p -> c.customerId().equals(p.partyId()))
                .filter(p -> to.accountNumber().equals(p.accountId()) && ownBank(p.bankCode())).isPresent();
        return saved ? KnownAs.SAVED_PAYEE : null;
    }

    /** The beneficiary to store: with the registered name of its name check for a PayNow link, as typed for any other. */
    OverseasCreditor named(String tenantId, String customerId, OverseasCreditor to) {
        String lookupId = to.proxyLookupId();
        if (lookupId == null) {
            return to;
        }
        ProxyRegisteredName check = read(() -> payments.proxyRegisteredName(tenantId, lookupId).orElse(null));
        if (check == null || !tenantId.equals(check.tenantId()) || !customerId.equals(check.partyId()) || !samePayee(tenantId, lookupId, to)) {
            throw new PaymentFailure("PROXY_LOOKUP_MISMATCH", "The name check does not belong to this payment.");
        }
        if ("EXPIRED".equals(check.status()) || check.expiresAt() == null || !check.expiresAt().isAfter(clock.instant())) {
            throw new PaymentFailure("PROXY_LOOKUP_EXPIRED", "The name check has expired.");
        }
        try {
            return to.withBeneficiaryName(storedForm(check.registeredName()));
        } catch (OverseasCreditor.Invalid e) {
            throw noName();
        }
    }

    private boolean samePayee(String tenantId, String lookupId, OverseasCreditor to) {
        return read(() -> payments.proxyPayee(tenantId, lookupId)).filter(p -> p.value() != null && p.value().equals(to.proxyValue())).isPresent();
    }

    private static String storedForm(String name) {
        if (name == null || name.isBlank()) {
            throw noName();
        }
        return Normalizer.normalize(name.strip(), Normalizer.Form.NFC);
    }

    /** The bank has no name it can screen: the same reason the screening stage gives, and nothing is started. */
    private static PaymentFailure noName() {
        return new PaymentFailure("SCREENING_NAME_UNAVAILABLE", "The payment cannot be made to this payee.");
    }

    private static <T> T read(Supplier<T> call) {
        try {
            return call.get();
        } catch (DownstreamUnavailableException e) {
            throw new NameCheckUnavailableException(e);
        }
    }
}
