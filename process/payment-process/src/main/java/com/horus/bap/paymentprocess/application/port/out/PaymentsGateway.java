package com.horus.bap.paymentprocess.application.port.out;

import com.horus.bap.commons.money.Money;
import java.util.Optional;

/** The payments service (order lifecycle and payee/rail directories). Mutating calls are idempotent on their key. */
public interface PaymentsGateway {

    record NewOrder(String paymentId, String paymentType, String partyId, String debtorAccountId, String creditorAccountId, Money amount,
                    String remittanceInformation, String endToEndId, String uetr) {
    }

    record Order(String paymentId, String status, Money projectedDailyTotal) {
    }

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

    Order createOrder(String tenantId, String key, NewOrder order);

    Order completeOrder(String tenantId, String key, String paymentId, String holdId, String journalId);

    Order rejectOrder(String tenantId, String key, String paymentId, String reasonCode, String reasonMessage);

    ProxyConfirmResult confirmProxyLookup(String tenantId, String key, String lookupId, String paymentId);

    Optional<FastParticipant> fastParticipant(String tenantId, String bankCode);

    Optional<Biller> biller(String tenantId, String billerCode);
}
