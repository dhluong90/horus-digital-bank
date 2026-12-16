package com.horus.bap.customer.config;

import com.horus.bap.customer.domain.screening.Action;
import com.horus.bap.customer.domain.screening.HitClass;
import com.horus.bap.customer.domain.screening.RolesMode;
import jakarta.validation.Valid;
import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.NotNull;
import java.util.Set;
import org.springframework.boot.context.properties.ConfigurationProperties;
import org.springframework.boot.context.properties.bind.DefaultValue;
import org.springframework.validation.annotation.Validated;

/**
 * Ongoing re-screening profile values (ADR-0012 decision 8). Changed only through the reviewed profile; a bank profile
 * adds floors that are checked at startup.
 *
 * @param bankProfile  true (the default) applies the bank floors: SINGLE roles mode, an interim hold that is off, and no enabled action are refused at startup; a demo opts out explicitly
 * @param hashKey      secret that seals maker-checker proposals (HMAC-SHA256); from the secret store, never committed
 * @param roles        who may propose and decide a disposition
 * @param actions      which of RESTRICT and SUSPEND this bank enables (DISMISS and LIFT are always available)
 * @param interimHold  the interim hold on a true hit
 */
@Validated
@ConfigurationProperties("customer.rescreen")
public record RescreenProperties(@DefaultValue("true") boolean bankProfile, String hashKey, @Valid @DefaultValue Roles roles,
                                 @DefaultValue({"RESTRICT", "SUSPEND"}) Set<Action> actions, @Valid @DefaultValue InterimHold interimHold) {

    /**
     * @param mode      SPLIT (default, the bank floor): analyst proposes, approver decides; SINGLE (demo only): maker and checker of DISMISS and LIFT hold the same role (two people)
     * @param operator  realm role that proposes and decides RESTRICT and SUSPEND, and DISMISS and LIFT in SINGLE mode
     * @param analyst   realm role that proposes DISMISS and LIFT in SPLIT mode
     * @param approver  realm role that decides DISMISS and LIFT in SPLIT mode
     */
    public record Roles(@NotNull @DefaultValue("SPLIT") RolesMode mode, @NotBlank @DefaultValue("compliance-operator") String operator,
                        @NotBlank @DefaultValue("compliance-analyst") String analyst,
                        @NotBlank @DefaultValue("compliance-approver") String approver) {
    }

    /**
     * @param enabled  false turns the interim hold off (refused in a bank profile)
     * @param minClass the weakest hit class that places the interim hold (TRUE_HIT by default; POSSIBLE_HIT places it for both)
     */
    public record InterimHold(@DefaultValue("true") boolean enabled, @NotNull @DefaultValue("TRUE_HIT") HitClass minClass) {
    }
}
