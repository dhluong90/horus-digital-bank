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

    /** Records the case and starts the process. The stages then run on their own; the result is read with {@link #get}. */
    PaymentCase start(StartPayment command);

    /** A customer sees only their own cases; a caller without a customer (a service) sees every case of the tenant. */
    PaymentCase get(String tenantId, String customerId, String paymentId);
}
