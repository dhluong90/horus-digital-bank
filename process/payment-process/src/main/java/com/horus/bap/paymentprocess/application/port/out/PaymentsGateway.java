package com.horus.bap.paymentprocess.application.port.out;

import java.util.Optional;

/** The payments service directories used by account validation: proxy lookup confirmation, FAST participants, billers. The order lifecycle is {@link OrdersV2Gateway}. */
public interface PaymentsGateway {

    /** Confirmed or pending PayNow proxy lookup record returned by {@code payments}. */
    record ProxyLookup(String lookupId, String partyId, String proxyType, String proxyValue,
                       String bankCode, String accountNumber, String payeeNameMasked, boolean onUs, String status) {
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
}
