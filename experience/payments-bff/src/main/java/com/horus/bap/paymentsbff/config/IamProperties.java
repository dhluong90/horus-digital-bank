package com.horus.bap.paymentsbff.config;

import jakarta.validation.constraints.NotBlank;
import java.time.Duration;
import java.util.List;
import org.springframework.boot.context.properties.ConfigurationProperties;
import org.springframework.boot.context.properties.bind.DefaultValue;
import org.springframework.validation.annotation.Validated;

/**
 * The iam service, for customer step-up (#372). Called with the same service token as payment-process.
 *
 * @param url             base URL of iam
 * @param readTimeout     how long to wait for iam; a challenge and a verify are short database writes
 * @param orderSignAction the step-up action whose binding the BFF derives from the stored payment order (amount, payee)
 * @param payeeKeys       binding keys, in order of preference, whose value is shown masked as the payee for other actions
 * @param moneyLockUnlockAction the step-up action whose binding the BFF derives from the customer's stored Money Lock (lock, account, amount)
 */
@Validated
@ConfigurationProperties("payments-bff.iam")
public record IamProperties(@NotBlank String url, @DefaultValue("3s") Duration readTimeout,
                            @DefaultValue("PAYMENT_ORDER_SIGN") @NotBlank String orderSignAction,
                            @DefaultValue({"payeeRef", "proxyValue"}) List<String> payeeKeys,
                            @DefaultValue("MONEY_LOCK_UNLOCK") @NotBlank String moneyLockUnlockAction) {
}
