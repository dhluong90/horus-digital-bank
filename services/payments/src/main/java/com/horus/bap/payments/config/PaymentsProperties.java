package com.horus.bap.payments.config;

import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.NotEmpty;
import org.springframework.boot.context.properties.ConfigurationProperties;
import org.springframework.boot.context.properties.bind.DefaultValue;
import org.springframework.validation.annotation.Validated;

/**
 * Settings of the payments service.
 *
 * @param businessZone time zone that decides which calendar day an order belongs to, for the daily total (IANA name)
 * @param limitChannels the channels a bank cap or a limit reservation may name, besides ALL; a cap for any other name is refused
 * @param limitTypes the limit types payments count under, the limitType values of the pay-limits rule set; a bank cap for any other name
 *     is refused, because no payment would meet it (#641)
 * @param limitTypeAliases other names of a limit type (key) and the limit type they count under (value), so a cap, an own limit and a
 *     payment meet whichever name was used (#641); the value must be one of limitTypes
 */
@Validated
@ConfigurationProperties("payments")
record PaymentsProperties(@NotBlank @DefaultValue("Asia/Singapore") String businessZone,
                          @DefaultValue({"MOBILE", "WEB"}) java.util.List<String> limitChannels,
                          @NotEmpty java.util.List<String> limitTypes,
                          java.util.Map<String, String> limitTypeAliases) {

    PaymentsProperties {
        limitTypeAliases = limitTypeAliases == null ? java.util.Map.of() : java.util.Map.copyOf(limitTypeAliases);
    }
}
