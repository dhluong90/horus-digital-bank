package com.horus.bap.payments.config;

import jakarta.validation.constraints.NotEmpty;
import jakarta.validation.constraints.NotNull;
import java.util.Set;
import org.springframework.boot.context.properties.ConfigurationProperties;
import org.springframework.boot.context.properties.bind.DefaultValue;
import org.springframework.validation.annotation.Validated;

/**
 * Own-bank name check (#370): which accounts at this bank may be paid, so the bank may show the holder's name.
 *
 * @param payableStatuses      core account statuses that can receive a payment; a status not listed is refused like an unknown account
 * @param blockingRestrictions core restrictions that stop credits; an account that has one is refused like an unknown account
 */
@Validated
@ConfigurationProperties("payments.own-bank-name")
public record OwnBankNameProperties(@NotEmpty @DefaultValue("ACTIVE") Set<String> payableStatuses,
                                    @NotNull @DefaultValue("CREDIT_BLOCKED") Set<String> blockingRestrictions) {
}
