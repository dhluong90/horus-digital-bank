package com.horus.bap.paymentprocess.application.port.out;

import java.util.Optional;

/** The payments service directories used by account validation: proxy lookup confirmation, FAST participants, billers. The order lifecycle is {@link OrdersV2Gateway}. */
public interface PaymentsGateway {

    /**
     * A confirmed PayNow proxy lookup as {@code payments} answers it. It carries no destination: the creditor's account, bank and
     * on-us flag stay in {@code payments}, bound to {@code lookupId}, and the order routes by that id (#292).
     */
    record ProxyLookup(String lookupId, String partyId, String payeeNameMasked, String status) {
    }

    /** Typed outcome of single-use proxy lookup confirmation. */
    sealed interface ProxyConfirmResult permits ProxyConfirmResult.Confirmed, ProxyConfirmResult.Refused {
        record Confirmed(ProxyLookup lookup) implements ProxyConfirmResult {
        }

        record Refused(String reasonCode, String reasonMessage) implements ProxyConfirmResult {
        }
    }

    /** Singapore FAST participant bank and account number format rule. */
    record FastParticipant(String bankCode, String bankName, String bic, String accountFormatRegex,
                           int minLength, int maxLength, boolean active) {
    }

    /** Registered biller configuration and settlement routing. */
    record Biller(String billerCode, String billerName, String settlementMode, String settlementAccountId,
                  String settlementBankCode, String referenceRegex, String status) {
    }

    /**
     * The PayNow proxy of a lookup as the customer gave it, for the fraud assessment only, read from {@code payments} by the service
     * token. Empty when the lookup is unknown. Personal data: never logged, kept in no process variable, sent to the fraud adapter only.
     */
    default Optional<ProxyPayee> proxyPayee(String tenantId, String lookupId) {
        return Optional.empty();
    }

    /** What payments says about the payee of a lookup: whose it is, its state, and the proxy kind ({@code scheme}) and value. */
    record ProxyPayee(String lookupId, String tenantId, String partyId, String status, String scheme, String value, String bankCode) {
        @Override
        public String toString() {
            return "ProxyPayee[lookupId=" + lookupId + ", scheme=" + scheme + "]";
        }
    }

    ProxyConfirmResult confirmProxyLookup(String tenantId, String key, String lookupId, String paymentId);

    Optional<FastParticipant> fastParticipant(String tenantId, String bankCode);

    Optional<Biller> biller(String tenantId, String billerCode);

    /**
     * The registered account name the hub returned for a resolved proxy or QR lookup, read from {@code payments} by the service
     * token for screening only. Empty when the lookup is unknown. Personal data: never logged, never returned to a channel.
     */
    Optional<ProxyRegisteredName> proxyRegisteredName(String tenantId, String lookupId);

    /**
     * The full name of the holder of an account at this bank, read by the service token for this customer (#744): from the customer's own
     * name check while it counts, and for a payee the bank knows ({@code knownAs}, else null) from the bank's core when there is
     * none. Personal data: never logged, never returned to a channel.
     */
    OwnBankName ownBankName(String tenantId, String customerId, String accountId, KnownAs knownAs);

    /** Why the bank knows the payee without a name check: the customer saved it, or a plan of the customer pays it. */
    enum KnownAs { SAVED_PAYEE, PLAN }

    /** The name, or the code payments refused with; never both. */
    record OwnBankName(String name, String refusal) {
        @Override
        public String toString() {
            return "OwnBankName[refusal=" + refusal + "]";
        }
    }

    /** How long the name check behind a lookup counts, read by the service token. Empty when the lookup is unknown. */
    Optional<NameCheck> nameCheck(String tenantId, String lookupId);

    /**
     * @param renewable true when payments checks the payee of this released payment again before it sends, so {@code expiresAt} does not end
     *                  the payment; false when it cannot and would refuse; null when {@code expiresAt} applies (#701)
     */
    record NameCheck(java.time.Instant expiresAt, Boolean renewable) {
    }

    /**
     * What payments says about a lookup for screening: whose it is, its tenant, state and life, and the registered name. Screening
     * checks the binding before it uses the name. The text never prints the name.
     */
    record ProxyRegisteredName(String lookupId, String tenantId, String partyId, String status, java.time.Instant expiresAt,
                               String registeredName) {
        @Override
        public String toString() {
            return "ProxyRegisteredName[lookupId=" + lookupId + ", status=" + status + "]";
        }
    }
}
