package com.horus.bap.payments.application.service;

import com.horus.bap.commons.money.Money;
import com.horus.bap.payments.domain.model.v2.BusinessCalendar;
import java.time.Duration;
import java.time.Instant;
import java.time.LocalDate;
import java.time.ZoneId;
import java.time.ZonedDateTime;
import java.util.Collections;
import java.util.Comparator;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Set;

/**
 * What the bank profile says about overseas payments (M6), as the service reads it from configuration: the corridors, per route the
 * cap, the beneficiary fields and the purposes (D-131, D-132, D-136), the quote ceiling, the resolution deadlines and the customer
 * wording of tracking (D-137). No corridor is named in code; a new country is a new entry in the profile.
 *
 * @param routeLevels        route (PAYNOW_XB, SWIFT) to the hub service level it is submitted with
 * @param corridors          ISO 3166 country of the beneficiary's account to its corridor
 * @param maxOpenQuotes      most quotes of one customer that no order has taken and that have not lapsed
 * @param resolutionDeadline service level to how long (elapsed time) after submission an unfinished payment goes to repair
 * @param resolutionWorkingDays service level to how many working days of the bank's calendar after submission an unfinished payment
 *                           goes to repair; it wins over {@code resolutionDeadline} for the same level
 * @param wording            tracking step to the words a customer reads; {@code LATE} is shown past the deadline
 */
public record OverseasPolicy(Map<String, String> routeLevels, Map<String, Corridor> corridors, int maxOpenQuotes,
                             Map<String, Duration> resolutionDeadline, Map<String, Integer> resolutionWorkingDays,
                             Map<String, Wording> wording) {

    /** Fields a route may require of the beneficiary; each names one check in {@link OverseasOrders}. */
    public enum Field { NAME, ADDRESS, ACCOUNT_NUMBER, IBAN, BANK_BIC, BANK_CLEARING_CODE, BANK_ABA, BANK_IFSC }

    /**
     * One row of the bank's fee table for a route (D-134): what the customer pays for one way of bearing the charges, from a date.
     * {@code demo} marks a placeholder figure that is not a price list.
     */
    public record Fee(String chargeBearer, Money fee, LocalDate effectiveFrom, boolean demo) {
    }

    /**
     * @param currency the currency the beneficiary receives; the corridor of a cap and a rate
     * @param routes   route to its rules; a route not listed is not offered for this country
     */
    public record Corridor(String country, String name, String currency, Map<String, Route> routes) {
        public Corridor {
            routes = Map.copyOf(routes);
        }
    }

    /**
     * @param cap                 most one payment may convert to, in the debit currency, read on the quote's converted amount; null for none
     * @param purposeRequired     whether the customer is asked for a purpose (D-131)
     * @param purposes            purpose code to the label the customer reads, in the order the customer sees them (D-154); empty means any
     *                            well-formed code is passed on
     * @param beneficiaryFields   what the order must carry about the beneficiary
     * @param identifierMethods   proxy methods a PayNow route resolves the beneficiary with (D-136)
     * @param quoteValidity       how long a quote on this route may be held (D-133); a hub expiry beyond it is cut back to it; null keeps the hub's
     * @param fees                the bank's fee table for the route; a quote whose fee differs from the row in force is not used; empty skips the check
     */
    public record Route(Money cap, boolean purposeRequired, Map<String, String> purposes, Set<Field> beneficiaryFields,
                        List<String> identifierMethods, Duration quoteValidity, List<Fee> fees) {
        public Route {
            purposes = inOrder(purposes);
            beneficiaryFields = Set.copyOf(beneficiaryFields);
            identifierMethods = List.copyOf(identifierMethods);
            fees = List.copyOf(fees);
        }

        public Route(Money cap, boolean purposeRequired, Map<String, String> purposes, Set<Field> beneficiaryFields,
                     List<String> identifierMethods) {
            this(cap, purposeRequired, purposes, beneficiaryFields, identifierMethods, null, List.of());
        }

        /** The fee of a way of bearing the charges in force on {@code date}: the row with the latest start on or before it. */
        public Optional<Fee> feeFor(String chargeBearer, LocalDate date) {
            return fees.stream().filter(f -> f.chargeBearer().equals(chargeBearer) && !f.effectiveFrom().isAfter(date))
                    .max(Comparator.comparing(Fee::effectiveFrom));
        }
    }

    public record Wording(String title, String line) {
    }

    public OverseasPolicy {
        routeLevels = Map.copyOf(routeLevels);
        corridors = inOrder(corridors);
        resolutionDeadline = Map.copyOf(resolutionDeadline);
        resolutionWorkingDays = Map.copyOf(resolutionWorkingDays);
        wording = Map.copyOf(wording);
    }

    /** An unmodifiable copy that keeps the configured order, which {@code Map.copyOf} does not. */
    private static <V> Map<String, V> inOrder(Map<String, V> configured) {
        return Collections.unmodifiableMap(new LinkedHashMap<>(configured));
    }

    /** No overseas route: a profile with no overseas payment type. */
    public static OverseasPolicy none() {
        return new OverseasPolicy(Map.of(), Map.of(), 20, Map.of(), Map.of(), Map.of());
    }

    public boolean enabled() {
        return !routeLevels.isEmpty();
    }

    /** The route a hub service level is reached by, or empty when the level is not overseas. */
    public Optional<String> routeOf(String serviceLevel) {
        return routeLevels.entrySet().stream().filter(e -> e.getValue().equals(serviceLevel)).map(Map.Entry::getKey).findFirst();
    }

    public boolean overseasLevel(String serviceLevel) {
        return routeLevels.containsValue(serviceLevel);
    }

    public Optional<Corridor> corridor(String country) {
        return Optional.ofNullable(country == null ? null : corridors.get(country));
    }

    public Optional<Route> route(String country, String route) {
        return corridor(country).map(c -> c.routes().get(route));
    }

    /** True when the level has a resolution deadline, in elapsed time or in working days. */
    public boolean hasDeadline(String serviceLevel) {
        return resolutionWorkingDays.containsKey(serviceLevel) || resolutionDeadline.containsKey(serviceLevel);
    }

    /**
     * When an unfinished payment submitted at {@code submittedAt} goes to repair. Working days are counted on the bank's calendar in the
     * business zone, so a Friday submission is not due on the Wednesday after a weekend; the time of day is kept.
     */
    public Optional<Instant> dueAt(String serviceLevel, Instant submittedAt, ZoneId zone, BusinessCalendar calendar) {
        Integer days = resolutionWorkingDays.get(serviceLevel);
        if (days != null) {
            ZonedDateTime at = submittedAt.atZone(zone);
            return Optional.of(calendar.addWorkingDays(at.toLocalDate(), days).atTime(at.toLocalTime()).atZone(zone).toInstant());
        }
        return Optional.ofNullable(resolutionDeadline.get(serviceLevel)).map(submittedAt::plus);
    }

    /** The latest instant by which a payment at the level can be due: nothing submitted after {@code now - this} is due yet. */
    public Duration shortestWait(String serviceLevel) {
        Integer days = resolutionWorkingDays.get(serviceLevel);
        return days != null ? Duration.ofDays(days) : resolutionDeadline.getOrDefault(serviceLevel, Duration.ZERO);
    }

    public Wording wordingFor(String step) {
        Wording w = wording.get(step);
        return w != null ? w : wording.getOrDefault("IN_PROGRESS", new Wording("In progress", "It is on its way."));
    }
}
