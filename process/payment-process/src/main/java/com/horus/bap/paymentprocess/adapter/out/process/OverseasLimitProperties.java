package com.horus.bap.paymentprocess.adapter.out.process;

import com.horus.bap.commons.money.Money;
import jakarta.validation.constraints.Min;
import jakarta.validation.constraints.Pattern;
import java.util.Map;
import org.springframework.boot.context.properties.ConfigurationProperties;
import org.springframework.boot.context.properties.bind.DefaultValue;
import org.springframework.validation.annotation.Validated;

/**
 * The customer's daily totals for the two overseas payment types, which the {@code pay-limits} rule set applies (M6). They were literals in
 * the rule set (SGD 1,000.00 and SGD 50,000.00, demo values until the bank sets its own); they are now bank configuration, and the same
 * two figures are the defaults. A tenant may override either one; a figure a tenant does not set falls back to the bank's default.
 *
 * @param currency                    currency of both totals
 * @param paynowCrossBorderDailyMinor daily total of {@code SG_XB_PAYNOW} in minor units of {@code currency}; 100000 is SGD 1,000.00, the
 *                                    simulator's PayNow link total
 * @param swiftOutDailyMinor          daily total of {@code SG_SWIFT_OUT} in minor units of {@code currency}; 5000000 is SGD 50,000.00
 * @param tenants                     overrides by tenant id
 */
@Validated
@ConfigurationProperties("payment-process.limits.overseas")
public record OverseasLimitProperties(@Pattern(regexp = "[A-Z]{3}") @DefaultValue("SGD") String currency,
                                      @Min(1) @DefaultValue("100000") long paynowCrossBorderDailyMinor,
                                      @Min(1) @DefaultValue("5000000") long swiftOutDailyMinor,
                                      @DefaultValue Map<String, Tenant> tenants) {

    /** A tenant's own figures; a missing one is the bank's default. */
    public record Tenant(@Pattern(regexp = "[A-Z]{3}") String currency, @Min(1) Long paynowCrossBorderDailyMinor,
                         @Min(1) Long swiftOutDailyMinor) {
    }

    /** The two totals of one tenant. */
    public record Totals(Money paynowCrossBorder, Money swiftOut) {
    }

    public static OverseasLimitProperties defaults() {
        return new OverseasLimitProperties("SGD", 100_000, 5_000_000, Map.of());
    }

    public Totals forTenant(String tenantId) {
        Tenant t = tenantId == null || tenants == null ? null : tenants.get(tenantId);
        String cur = t == null || t.currency() == null ? currency : t.currency();
        long xb = t == null || t.paynowCrossBorderDailyMinor() == null ? paynowCrossBorderDailyMinor : t.paynowCrossBorderDailyMinor();
        long swift = t == null || t.swiftOutDailyMinor() == null ? swiftOutDailyMinor : t.swiftOutDailyMinor();
        return new Totals(Money.ofMinor(cur, xb), Money.ofMinor(cur, swift));
    }
}
