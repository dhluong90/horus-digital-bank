package com.horus.bap.payments.config;

import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.NotEmpty;
import java.util.List;
import org.springframework.boot.context.properties.ConfigurationProperties;
import org.springframework.boot.context.properties.bind.DefaultValue;
import org.springframework.validation.annotation.Validated;

/**
 * Who counts as an operator on the operator API (kill switch, operator block, control audit; D-101, #305).
 *
 * @param role    the realm role an operator's token carries ({@code realm_access.roles}); no service or customer token has it
 * @param clients the sign-in clients ({@code azp}) an operator signs in through; a token from any other client is refused
 */
@Validated
@ConfigurationProperties("payments.operator")
public record OperatorProperties(@NotBlank @DefaultValue("payments-operator") String role,
                                 @NotEmpty @DefaultValue("payments-operator") List<String> clients) {
}
