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

    ProxyConfirmResult confirmProxyLookup(String tenantId, String key, String lookupId, String paymentId);

    Optional<FastParticipant> fastParticipant(String tenantId, String bankCode);

    Optional<Biller> biller(String tenantId, String billerCode);

    /**
     * The registered account name the hub returned for a resolved proxy or QR lookup, read from {@code payments} by the service
     * token for screening only. Empty when the lookup is unknown. Personal data: never logged, never returned to a channel.
     */
    Optional<ProxyRegisteredName> proxyRegisteredName(String tenantId, String lookupId);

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
