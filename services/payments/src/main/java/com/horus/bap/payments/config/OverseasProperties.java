package com.horus.bap.payments.config;

import com.horus.bap.commons.money.Money;
import com.horus.bap.payments.application.service.OverseasPolicy;
import jakarta.validation.Valid;
import jakarta.validation.constraints.Min;
import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.NotNull;
import jakarta.validation.constraints.Pattern;
import java.time.Duration;
import java.util.EnumSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import org.springframework.boot.context.properties.ConfigurationProperties;
import org.springframework.boot.context.properties.bind.DefaultValue;
import org.springframework.validation.annotation.Validated;

/**
 * Overseas payments (M6, #333 to #336). Mirrors the bank profile ({@code corridors}, {@code serviceLevels.*.resolutionDeadline},
 * {@code paymentTypes.*.routes}); the fee table, the rate table and the quote life belong to the hub's profile, not to this service.
 *
 * @param routes             route to the hub service level it is submitted with, for example {@code PAYNOW_XB: XB_PAYNOW}
 * @param corridors          country of the beneficiary's account (ISO 3166 alpha-2) to its corridor
 * @param maxOpenQuotes      most quotes of one customer that no order has taken and that have not lapsed (429 above it)
 * @param quoteRetention     how long after expiry an untaken quote is kept before it is purged
 * @param resolutionDeadline service level to how long after submission an unfinished payment goes to repair; a level not listed has none
 * @param wording            what a customer reads for each tracking step (and {@code LATE}); the table of #336
 */
@Validated
@ConfigurationProperties("payments.overseas")
public record OverseasProperties(@NotNull @DefaultValue Map<String, String> routes,
                                 @NotNull @DefaultValue Map<String, @Valid Corridor> corridors,
                                 @Min(1) @DefaultValue("20") int maxOpenQuotes,
                                 @NotNull @DefaultValue("PT1H") Duration quoteRetention,
                                 @NotNull @DefaultValue Map<String, Duration> resolutionDeadline,
                                 @NotNull @DefaultValue Map<String, @Valid Wording> wording,
                                 @Valid @NotNull @DefaultValue Sweep sweep) {

    /**
     * @param currency the currency the beneficiary receives
     * @param routes   route to its rules; a route not listed is not offered for the country
     */
    public record Corridor(@NotBlank String name, @NotBlank @Pattern(regexp = "^[A-Z]{3}$") String currency,
                           @NotNull Map<String, @Valid Route> routes) {
    }

    /**
     * @param cap               {@code "<amount> <CCY>"}: the most one payment may convert to, in the debit currency (D-132); omitted for none
     * @param purposeRequired   whether the customer is asked for a purpose (D-131)
     * @param purposes          purpose code (ISO 20022 external code) to the label the customer reads
     * @param beneficiaryFields what the order must carry about the beneficiary (D-136)
     * @param identifierMethods the proxy methods that resolve the beneficiary on a PayNow route
     */
    public record Route(@Pattern(regexp = "^[0-9]+(\\.[0-9]+)? [A-Z]{3}$") String cap, @DefaultValue("false") boolean purposeRequired,
                        @NotNull @DefaultValue Map<String, String> purposes,
                        @NotNull @DefaultValue List<OverseasPolicy.Field> beneficiaryFields,
                        @NotNull @DefaultValue List<String> identifierMethods) {
    }

    public record Wording(@NotBlank String title, @NotBlank String line) {
    }

    /** The resolution-deadline sweep: payments past their deadline go to repair. */
    public record Sweep(@DefaultValue("true") boolean enabled, @NotNull @DefaultValue("PT1M") Duration interval,
                        @NotNull @DefaultValue("PT30S") Duration initialDelay, @Min(1) @DefaultValue("50") int batch) {
    }

    public OverseasPolicy policy() {
        Map<String, OverseasPolicy.Corridor> out = new LinkedHashMap<>();
        corridors.forEach((country, c) -> {
            Map<String, OverseasPolicy.Route> rs = new LinkedHashMap<>();
            c.routes().forEach((route, r) -> rs.put(route, new OverseasPolicy.Route(cap(r.cap()), r.purposeRequired(), r.purposes(),
                    r.beneficiaryFields().isEmpty() ? EnumSet.noneOf(OverseasPolicy.Field.class) : EnumSet.copyOf(r.beneficiaryFields()),
                    r.identifierMethods())));
            out.put(country, new OverseasPolicy.Corridor(country, c.name(), c.currency(), rs));
        });
        Map<String, OverseasPolicy.Wording> words = new LinkedHashMap<>();
        wording.forEach((step, w) -> words.put(step, new OverseasPolicy.Wording(w.title(), w.line())));
        return new OverseasPolicy(routes, out, maxOpenQuotes, resolutionDeadline, words);
    }

    private static Money cap(String text) {
        if (text == null) {
            return null;
        }
        String[] parts = text.trim().split(" ");
        Money cap = Money.of(parts[1], parts[0]);
        if (cap.isNegative() || cap.isZero()) {
            throw new IllegalArgumentException("a corridor cap must be positive, was '" + text + "'");
        }
        return cap;
    }

    /** Startup guard: a corridor cap or route that cannot be read stops the service instead of loosening the control. */
    public OverseasProperties {
        corridors.forEach((country, c) -> {
            if (!country.matches("^[A-Z]{2}$")) {
                throw new IllegalArgumentException("a corridor key is an ISO 3166 alpha-2 country, was '" + country + "'");
            }
            c.routes().forEach((route, r) -> {
                if (!routes.containsKey(route)) {
                    throw new IllegalArgumentException("corridor " + country + " names route " + route + " which is not in payments.overseas.routes");
                }
                cap(r.cap());
            });
        });
        Set<String> steps = wording.keySet();
        if (!routes.isEmpty() && !steps.contains("IN_PROGRESS")) {
            throw new IllegalArgumentException("payments.overseas.wording needs an IN_PROGRESS entry, the neutral step (D-137)");
        }
    }
}
