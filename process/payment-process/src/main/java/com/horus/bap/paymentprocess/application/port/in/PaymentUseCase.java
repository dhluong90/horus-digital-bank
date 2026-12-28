package com.horus.bap.paymentprocess.application.port.in;

import com.horus.bap.commons.money.Money;
import com.horus.bap.paymentprocess.domain.model.ExternalCreditor;
import com.horus.bap.paymentprocess.domain.model.PaymentCase;

public interface PaymentUseCase {

    /**
     * A payment request. The creditor is either {@code creditorAccountId} (an account of the payer at this bank) or
     * {@code creditorAccount} (an account at another bank); the payment type's creditor kind says which one it must be.
     */
    record StartPayment(String tenantId, String customerId, String paymentType, String debtorAccountId,
                        String creditorAccountId, ExternalCreditor creditorAccount, Money amount, String remittanceInformation,
                        String endToEndId, String payeeId, String proxyLookupId, String qrPayload, String channel, String deviceId,
                        String billerCode, String billReference, com.horus.bap.paymentprocess.domain.model.ScheduleSpec schedule,
                        com.horus.bap.paymentprocess.domain.model.OverseasCreditor overseas) {

        /** A request that pays no overseas beneficiary. */
        public StartPayment(String tenantId, String customerId, String paymentType, String debtorAccountId,
                            String creditorAccountId, ExternalCreditor creditorAccount, Money amount, String remittanceInformation,
                            String endToEndId, String payeeId, String proxyLookupId, String qrPayload, String channel, String deviceId,
                            String billerCode, String billReference, com.horus.bap.paymentprocess.domain.model.ScheduleSpec schedule) {
            this(tenantId, customerId, paymentType, debtorAccountId, creditorAccountId, creditorAccount, amount, remittanceInformation,
                    endToEndId, payeeId, proxyLookupId, qrPayload, channel, deviceId, billerCode, billReference, schedule, null);
        }

        /** A request with no schedule: a payment for today. */
        public StartPayment(String tenantId, String customerId, String paymentType, String debtorAccountId,
                            String creditorAccountId, ExternalCreditor creditorAccount, Money amount, String remittanceInformation,
                            String endToEndId, String payeeId, String proxyLookupId, String qrPayload, String channel, String deviceId,
                            String billerCode, String billReference) {
            this(tenantId, customerId, paymentType, debtorAccountId, creditorAccountId, creditorAccount, amount, remittanceInformation,
                    endToEndId, payeeId, proxyLookupId, qrPayload, channel, deviceId, billerCode, billReference, null);
        }

        /** A request with no biller named. */
        public StartPayment(String tenantId, String customerId, String paymentType, String debtorAccountId,
                            String creditorAccountId, ExternalCreditor creditorAccount, Money amount, String remittanceInformation,
                            String endToEndId, String payeeId, String proxyLookupId, String qrPayload, String channel, String deviceId) {
            this(tenantId, customerId, paymentType, debtorAccountId, creditorAccountId, creditorAccount, amount, remittanceInformation,
                    endToEndId, payeeId, proxyLookupId, qrPayload, channel, deviceId, null, null, null);
        }

        /** A request with no device named; the new-device cooling-off then treats the device as new. */
        public StartPayment(String tenantId, String customerId, String paymentType, String debtorAccountId,
                            String creditorAccountId, ExternalCreditor creditorAccount, Money amount, String remittanceInformation,
                            String endToEndId, String payeeId, String proxyLookupId, String qrPayload, String channel) {
            this(tenantId, customerId, paymentType, debtorAccountId, creditorAccountId, creditorAccount, amount, remittanceInformation,
                    endToEndId, payeeId, proxyLookupId, qrPayload, channel, null);
        }

        /** The scanned QR payload is personal data and never printed. */
        @Override
        public String toString() {
            return "StartPayment[paymentType=" + paymentType + ", debtorAccountId=" + debtorAccountId + ", amount=" + amount
                    + ", proxyLookupId=" + proxyLookupId + ", qrPayload=" + (qrPayload == null ? null : "****")
                    + ", billReference=" + (billReference == null ? null : "****") + ", overseas=" + overseas + "]";
        }
    }

    /** Reads everything other services know about the payment and opens its case, not stored yet. Call it outside a transaction. */
    Prepared prepare(StartPayment command);

    /** Stores the payment and starts its process. Asks no other service, so it may run in a transaction. */
    PaymentCase start(Prepared payment);

    /** Both steps, for a caller with no transaction open. */
    default PaymentCase start(StartPayment command) {
        return start(prepare(command));
    }

    /**
     * The one payment that was checked, as it will be stored: tenant, customer, accounts and payee are its own, so the answers read for it
     * cannot be used for another. {@code payeeNew} is what the customer record says of its payee; the QR payload is never printed.
     */
    record Prepared(PaymentCase payment, boolean payeeNew, String channel, String qrPayload) {
        @Override
        public String toString() {
            return "Prepared[" + payment + "]";
        }
    }

    /** A customer sees only their own cases; a caller without a customer (a service) sees every case of the tenant. */
    PaymentCase get(String tenantId, String customerId, String paymentId);
}
