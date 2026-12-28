package com.horus.bap.payments.config;

import jakarta.validation.Valid;
import jakarta.validation.constraints.Max;
import jakarta.validation.constraints.Min;
import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.NotEmpty;
import jakarta.validation.constraints.NotNull;
import java.time.Duration;
import java.util.List;
import java.util.Map;
import org.springframework.boot.context.properties.ConfigurationProperties;
import org.springframework.boot.context.properties.bind.DefaultValue;
import org.springframework.validation.annotation.Validated;

/**
 * Payments operations: the repair queue, search and trace, evidence export and the match with the hub (#328 to #330). Every business
 * value is here, not in code. The defaults are the values decided for the digital bank (D-124 to D-130); a bank profile overrides them.
 *
 * @param roles    the realm role names of the three operator roles (the scopes are fixed by the contract and the iam catalogue)
 * @param repair   the repair queue
 * @param search   the payment search
 * @param evidence the evidence export
 * @param match    the match with the hub's daily order report
 * @param moneyCase the money case Payments Operations owns (D-127)
 * @param sla      the age after which an open case is late
 */
@Validated
@ConfigurationProperties("payments.ops")
public record OpsProperties(@Valid @NotNull @DefaultValue Roles roles, @Valid @NotNull @DefaultValue Repair repair,
                            @Valid @NotNull @DefaultValue Search search, @Valid @NotNull @DefaultValue Evidence evidence,
                            @Valid @NotNull @DefaultValue Match match, @Valid @NotNull @DefaultValue MoneyCase moneyCase,
                            @Valid @NotNull @DefaultValue Sla sla) {

    /** @param maker the realm role of a maker; @param checker of a checker; @param viewer of a viewer. */
    public record Roles(@NotBlank @DefaultValue("payments-ops-maker") String maker,
                        @NotBlank @DefaultValue("payments-ops-checker") String checker,
                        @NotBlank @DefaultValue("payments-ops-viewer") String viewer) {
    }

    /**
     * @param lease              how long a claim holds a case (D-124: 15 minutes); every action of the holder renews it
     * @param tenantLeases       a lease length for a tenant that wants another, by tenant id (a tenant setting, D-124)
     * @param leaseMin           shortest lease any setting may give; @param leaseMax the longest (a lease of zero or of days would defeat D-124)
     * @param evidenceMaxAge     a stored hub answer older than this is fetched again when the checker approves (D-126: one hour)
     * @param flagAfterRejections a case rejected this many times is flagged for the checker's supervisor (D-125: two)
     * @param kinds              the kinds of case the process may open; the kind of an order that became UNKNOWN is {@code unknownKind}
     * @param unknownKind        the kind opened when an order's outcome is unknown
     * @param matchKind          the kind opened when an operator takes a match difference into repair
     * @param maxText            longest note or reason an operator may write
     * @param failedReasons      the reason codes a maker may give to resolve as failed or to release an order
     */
    public record Repair(@NotNull @DefaultValue("PT15M") Duration lease, Map<String, Duration> tenantLeases,
                         @NotNull @DefaultValue("PT1M") Duration leaseMin, @NotNull @DefaultValue("PT2H") Duration leaseMax,
                         @NotNull @DefaultValue("PT1H") Duration evidenceMaxAge,
                         @Min(1) @Max(10) @DefaultValue("2") int flagAfterRejections,
                         @NotEmpty @DefaultValue({"UNKNOWN_OUTCOME", "NEVER_SUBMITTED", "STUCK_AT_HUB", "STAGE_TIMEOUT", "MATCH_DIFFERENCE"})
                         List<String> kinds,
                         @NotBlank @DefaultValue("UNKNOWN_OUTCOME") String unknownKind,
                         @NotBlank @DefaultValue("MATCH_DIFFERENCE") String matchKind,
                         @Min(20) @Max(2000) @DefaultValue("500") int maxText,
                         @NotEmpty @DefaultValue({"NOT_RECEIVED_BY_HUB", "REJECTED_BY_HUB", "CUSTOMER_CANCELLED", "OPERATOR_RELEASED"})
                         List<String> failedReasons) {

        public Repair {
            tenantLeases = tenantLeases == null ? Map.of() : Map.copyOf(tenantLeases);
            if (leaseMin != null && leaseMax != null) {
                java.util.stream.Stream.concat(java.util.stream.Stream.of(lease), tenantLeases.values().stream()).filter(java.util.Objects::nonNull)
                        .filter(d -> d.compareTo(leaseMin) < 0 || d.compareTo(leaseMax) > 0).findAny().ifPresent(d -> {
                            throw new IllegalArgumentException("a repair lease must be between " + leaseMin + " and " + leaseMax + ", not " + d);
                        });
            }
        }

        /** The lease of the tenant: its own setting, else the bank's. */
        public Duration leaseFor(String tenantId) {
            return tenantLeases.getOrDefault(tenantId, lease);
        }
    }

    /** @param defaultLimit page size when none is asked; @param maxLimit largest page. */
    public record Search(@Min(1) @Max(200) @DefaultValue("25") int defaultLimit, @Min(1) @Max(200) @DefaultValue("100") int maxLimit) {
    }

    /**
     * @param minReason   shortest reason an export needs (D-128); @param maxReason the longest
     * @param fileSuffix  the suffix of the evidence file name
     * @param notice      the line at the head of every evidence file (D-158)
     */
    public record Evidence(@Min(3) @Max(200) @DefaultValue("8") int minReason, @Min(20) @Max(2000) @DefaultValue("500") int maxReason,
                           @NotBlank @DefaultValue("-evidence.json") String fileSuffix,
                           @NotBlank @DefaultValue("Internal to the bank. Do not give to the customer.") String notice) {
    }

    /**
     * @param oursOnlyGrace  an order sent less than this before the cut-off, or before the report, is not yet an exception (the hub's default is 5 minutes)
     * @param pageSize       lines asked of the hub per page (the hub's maximum is 500)
     * @param maxLines       most lines one run reads; a larger day ends the run, because a partial report proves nothing
     * @param hubOnlyRaisesSecurity a hub-only order is also raised to Security and Fraud at once (D-127)
     *                       The business day is the one of {@code payments.business-zone}, the tenant profile's zone; there is no second setting.
     */
    public record Match(@NotNull @DefaultValue("PT5M") Duration oursOnlyGrace, @Min(1) @Max(500) @DefaultValue("500") int pageSize,
                        @Min(500) @Max(200000) @DefaultValue("50000") int maxLines,
                        @DefaultValue("true") boolean hubOnlyRaisesSecurity) {
    }

    /** @param owner the team that owns the case; @param financeInvolved Finance posts the suspense entry; @param due the target time to resolve. */
    public record MoneyCase(@NotBlank @DefaultValue("Payments Operations") String owner, @DefaultValue("true") boolean financeInvolved,
                            @NotNull @DefaultValue("PT24H") Duration due) {
    }

    /**
     * @param repairByKind  how long a repair case of a kind may stay open before it is late, by kind (an order whose outcome is unknown
     *                      is the most urgent: the customer does not know whether the money went)
     * @param repairDefault the target for a kind not listed
     */
    public record Sla(Map<String, Duration> repairByKind, @NotNull @DefaultValue("PT8H") Duration repairDefault) {

        public Sla {
            if (repairByKind == null || repairByKind.isEmpty()) {
                repairByKind = Map.of("UNKNOWN_OUTCOME", Duration.ofHours(4));
            } else {
                repairByKind = Map.copyOf(repairByKind);
            }
        }

        public Duration repairTarget(String kind) {
            return repairByKind.getOrDefault(kind, repairDefault);
        }
    }
}
