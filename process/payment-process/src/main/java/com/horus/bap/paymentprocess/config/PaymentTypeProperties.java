package com.horus.bap.paymentprocess.config;

import com.horus.bap.paymentprocess.domain.model.CreditorKind;
import com.horus.bap.paymentprocess.domain.model.PaymentTypeCatalog;
import jakarta.validation.Valid;
import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.NotEmpty;
import jakarta.validation.constraints.NotNull;
import java.util.LinkedHashMap;
import java.util.Map;
import java.util.Set;
import org.springframework.boot.context.properties.ConfigurationProperties;
import org.springframework.validation.annotation.Validated;

/**
 * The payment types this process accepts, from the bank profile's {@code paymentTypes} (ADR-0009). Adding a type here, with
 * the rule sets that know it, is all it takes to run it through {@code payment-order}.
 *
 * @param paymentTypes every active payment type by its code, for example {@code SG_FAST_ACCOUNT}
 */
@Validated
@ConfigurationProperties("payment-process")
public record PaymentTypeProperties(@NotEmpty Map<String, @Valid PaymentType> paymentTypes) {

    /**
     * One payment type.
     *
     * @param methodKind the creditor validation method: {@code ON_US_ACCOUNT}, {@code OWN_ACCOUNT}, {@code FAST_ACCOUNT}, ...
     * @param creditor   {@code OWN_ACCOUNT} (an account of the payer here), {@code OTHER_BANK_ACCOUNT}, {@code PROXY}, {@code BILLER} or
     *                   {@code OVERSEAS}
     * @param route      the hub route of an {@code OVERSEAS} type (for example {@code PAYNOW_XB} or {@code SWIFT}); payments checks the
     *                   order against the route of the payment type in the bank profile, so this must agree with it
     */
    public record PaymentType(@NotBlank String methodKind, @NotNull CreditorKind creditor, String route) { }

    /**
     * The types {@code pay-step-up} rule SU-OWN-TRANSFER-SKIP lets through without confirmation because they only move money
     * between the customer's own accounts. The rule skips on the type name, so each must be mapped to {@code OWN_ACCOUNT}.
     */
    public static final Set<String> OWN_ACCOUNT_ONLY_TYPES = Set.of("OWN_TRANSFER", "SG_INTERNAL_OWN");

    /** Fails at boot when a type that skips step-up could pay anyone but the customer's own account. */
    public PaymentTypeProperties {
        if (paymentTypes != null) {
            for (String code : OWN_ACCOUNT_ONLY_TYPES) {
                PaymentType t = paymentTypes.get(code);
                if (t != null && t.creditor() != CreditorKind.OWN_ACCOUNT) {
                    throw new IllegalStateException("Payment type " + code + " skips step-up and must map to creditor OWN_ACCOUNT, not "
                            + t.creditor());
                }
            }
        }
    }

    public PaymentTypeCatalog catalog() {
        Map<String, PaymentTypeCatalog.Settings> settings = new LinkedHashMap<>();
        paymentTypes.forEach((code, t) -> settings.put(code, new PaymentTypeCatalog.Settings(t.methodKind(), t.creditor(), t.route())));
        return new PaymentTypeCatalog(settings);
    }
}
