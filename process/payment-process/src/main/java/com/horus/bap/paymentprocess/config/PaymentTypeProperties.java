package com.horus.bap.paymentprocess.config;

import com.horus.bap.paymentprocess.domain.model.CreditorKind;
import com.horus.bap.paymentprocess.domain.model.PaymentTypeCatalog;
import jakarta.validation.Valid;
import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.NotEmpty;
import jakarta.validation.constraints.NotNull;
import java.util.LinkedHashMap;
import java.util.Map;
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
     * @param creditor   {@code OWN_ACCOUNT} (an account of the payer here) or {@code OTHER_BANK_ACCOUNT}
     */
    public record PaymentType(@NotBlank String methodKind, @NotNull CreditorKind creditor) {
    }

    public PaymentTypeCatalog catalog() {
        Map<String, PaymentTypeCatalog.Settings> settings = new LinkedHashMap<>();
        paymentTypes.forEach((code, t) -> settings.put(code, new PaymentTypeCatalog.Settings(t.methodKind(), t.creditor())));
        return new PaymentTypeCatalog(settings);
    }
}
