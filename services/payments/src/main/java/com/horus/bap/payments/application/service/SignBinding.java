package com.horus.bap.payments.application.service;

import com.horus.bap.payments.domain.model.v2.PaymentOrderV2;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.util.Base64;
import java.util.LinkedHashMap;
import java.util.Map;

/**
 * The facts a customer approves when signing a payment order, as iam's {@code PAYMENT_ORDER_SIGN} binding (ADR-0010). Built
 * only from the stored order, never from a request, so a step-up for S$100 cannot sign S$1,000 and a step-up for one order
 * cannot sign another. The payments-bff builds the same facts when it starts the challenge.
 */
final class SignBinding {

    private SignBinding() {
    }

    /** paymentId, debtorAccountId, creditorRef, currency and amountMinor of the stored order. */
    static Map<String, String> of(PaymentOrderV2 o) {
        Map<String, String> facts = new LinkedHashMap<>();
        facts.put("paymentId", o.paymentId());
        facts.put("debtorAccountId", o.debtorAccountId());
        facts.put("creditorRef", creditorRef(o));
        facts.put("currency", o.amount().currency().getCurrencyCode());
        facts.put("amountMinor", Long.toString(o.amount().minorUnits()));
        return facts;
    }

    /**
     * Where the money goes, in one string: the account number (with {@code bankCode:} in front for another bank), the proxy
     * lookup id, the biller code, or for an overseas beneficiary the keyed digest made when the order was accepted
     * ({@code OVERSEAS1:<kid>:<hex>}, ADR-0014), which no longer changes. No account, IBAN or proxy value of an overseas beneficiary
     * is read here, and there is no fallback to one. Blank when the order has none, which no approved binding matches.
     */
    static String creditorRef(PaymentOrderV2 o) {
        String kind = o.creditorKind() == null ? "" : o.creditorKind();
        String ref = switch (kind) {
            case "ACCOUNT" -> {
                String bank = o.creditorField("bankCode");
                String account = o.creditorField("accountNumber");
                yield bank == null || bank.isBlank() ? account : bank + ":" + account;
            }
            case "PROXY" -> o.creditorField("proxyLookupId");
            case "BILLER" -> o.creditorField("billerCode");
            case "OVERSEAS" -> o.creditorField("creditorRef");
            default -> null;
        };
        return ref == null ? "" : ref;
    }

    /** The key id the overseas digest of an order was made with; empty for any other order and for an order that has none. */
    static java.util.Optional<String> bindingKid(PaymentOrderV2 o) {
        return "OVERSEAS".equals(o.creditorKind()) ? com.horus.bap.commons.binding.CreditorBinding.kidOf(o.creditorField("creditorRef"))
                : java.util.Optional.empty();
    }

    /**
     * The Idempotency-Key of the use at iam: one per order and sign call, at most 64 characters. A retry of the same sign call
     * after a lost answer gets iam's first result back; a new sign call cannot reuse a spent token.
     */
    static String consumeKey(String tenantId, String paymentId, String signKey) {
        try {
            byte[] digest = MessageDigest.getInstance("SHA-256")
                    .digest((tenantId + "\n" + paymentId + "\n" + signKey).getBytes(StandardCharsets.UTF_8));
            return "pay-sign-" + Base64.getUrlEncoder().withoutPadding().encodeToString(digest);
        } catch (NoSuchAlgorithmException e) {
            throw new IllegalStateException("SHA-256 is not available", e);
        }
    }
}
