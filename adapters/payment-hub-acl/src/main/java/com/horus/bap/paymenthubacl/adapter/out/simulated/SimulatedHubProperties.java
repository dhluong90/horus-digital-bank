package com.horus.bap.paymenthubacl.adapter.out.simulated;

import jakarta.validation.Valid;
import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.NotNull;
import java.time.Duration;
import java.time.ZoneId;
import java.util.List;
import java.util.Map;
import org.springframework.boot.context.properties.ConfigurationProperties;
import org.springframework.boot.context.properties.bind.ConstructorBinding;
import org.springframework.validation.annotation.Validated;

/**
 * The {@code simulated} hub backend (D-079). Used only when {@code acl.payment-hub.backend=simulated}.
 *
 * @param controlEnabled    expose the control API under {@code /hub/v1/simulator}; tests and demos only, never in a bank profile
 * @param statusPush        default capability: push statuses (false is poll-only mode)
 * @param honoursValidUntil default capability: the hub refuses an order it first sees after {@code validUntil}
 * @param consumesHold      default capability: the hub consumes the channel hold named by {@code holdReference}
 * @param stepDelay         time between two statuses of one order (ACTC, ACCP, ACSP, ACSC)
 * @param lateDelay         when the final status comes in the LATE_STATUS case; longer than the channel's status timer (20 s)
 * @param recallDelay       time before the scheme answers a recall request
 * @param proxyLookupTtl    how long a proxy lookup id stays valid
 * @param zone              the bank's time zone, for business dates and hub references
 * @param proxies           the seeded PayNow directory; registrations and the control API change it while it runs
 * @param ownBankCode       the simulated bank's own participant code: a proxy registered through the hub is held there,
 *                          and a seeded entry with any other code is held at another bank
 * @param coreLink          share one set of books with the simulated core (#348); off unless a test or the demo turns it on
 * @param mandates          GIRO mandate requests of the test bank (#313): how long a request lives
 * @param fx                firm FX quotes (#352): the quote life, the rates and the fee table
 * @param tracking          the tracking steps of an overseas payment (#353)
 */
@Validated
@ConfigurationProperties("acl.payment-hub.simulated")
public record SimulatedHubProperties(boolean controlEnabled, Boolean statusPush, Boolean honoursValidUntil, Boolean consumesHold,
                                     Duration stepDelay, Duration lateDelay, Duration recallDelay, Duration proxyLookupTtl,
                                     ZoneId zone, @Valid List<Proxy> proxies, String ownBankCode, @Valid CoreLink coreLink,
                                     @Valid Mandates mandates, @Valid Fx fx, @Valid Tracking tracking) {

    /** The shape before the mandate settings; every other value is the same. */
    public SimulatedHubProperties(boolean controlEnabled, Boolean statusPush, Boolean honoursValidUntil, Boolean consumesHold,
                                  Duration stepDelay, Duration lateDelay, Duration recallDelay, Duration proxyLookupTtl,
                                  ZoneId zone, List<Proxy> proxies, String ownBankCode, CoreLink coreLink) {
        this(controlEnabled, statusPush, honoursValidUntil, consumesHold, stepDelay, lateDelay, recallDelay, proxyLookupTtl, zone,
                proxies, ownBankCode, coreLink, null, null, null);
    }

    /** The shape before the mandate settings and after the FX and tracking settings. */
    public SimulatedHubProperties(boolean controlEnabled, Boolean statusPush, Boolean honoursValidUntil, Boolean consumesHold,
                                  Duration stepDelay, Duration lateDelay, Duration recallDelay, Duration proxyLookupTtl,
                                  ZoneId zone, List<Proxy> proxies, String ownBankCode, CoreLink coreLink, Fx fx, Tracking tracking) {
        this(controlEnabled, statusPush, honoursValidUntil, consumesHold, stepDelay, lateDelay, recallDelay, proxyLookupTtl, zone,
                proxies, ownBankCode, coreLink, null, fx, tracking);
    }

    @ConstructorBinding
    public SimulatedHubProperties {
        statusPush = statusPush == null || statusPush;
        honoursValidUntil = honoursValidUntil == null || honoursValidUntil;
        consumesHold = consumesHold == null || consumesHold;
        stepDelay = stepDelay == null ? Duration.ofMillis(500) : stepDelay;
        lateDelay = lateDelay == null ? Duration.ofSeconds(30) : lateDelay;
        recallDelay = recallDelay == null ? Duration.ofSeconds(2) : recallDelay;
        proxyLookupTtl = proxyLookupTtl == null ? Duration.ofMinutes(5) : proxyLookupTtl;
        zone = zone == null ? ZoneId.of("Asia/Singapore") : zone;
        proxies = proxies == null ? List.of() : List.copyOf(proxies);
        ownBankCode = ownBankCode == null || ownBankCode.isBlank() ? "HORUSSGSG" : ownBankCode;
        coreLink = coreLink == null ? new CoreLink(false, null, null, null, null, null) : coreLink;
        mandates = mandates == null ? new Mandates(null, null, null) : mandates;
        fx = fx == null ? new Fx(null, null, null, null, null, null, null) : fx;
        tracking = tracking == null ? new Tracking(true, null) : tracking;
    }

    /**
     * How long an eDDA request lives at the test bank. A request lapses at the lesser of the organisation's own expiry and the
     * bank's maximum for the tenant; a mandate itself never expires (D-117). The bank maximum is a per-tenant profile value.
     *
     * @param organisationTtl   the organisation's expiry of a request when the control call names none; default seven days
     * @param bankMaxLifetime   the bank's maximum life of a request, for tenants not named below; default seven days. The
     *                          scheme's real approval window is for the bank to confirm against the scheme rules
     * @param bankMaxByTenant   the bank's maximum per tenant id, overriding {@code bankMaxLifetime}
     */
    public record Mandates(Duration organisationTtl, Duration bankMaxLifetime, java.util.Map<String, Duration> bankMaxByTenant) {

        public Mandates {
            organisationTtl = organisationTtl == null ? Duration.ofDays(7) : organisationTtl;
            bankMaxLifetime = bankMaxLifetime == null ? Duration.ofDays(7) : bankMaxLifetime;
            bankMaxByTenant = bankMaxByTenant == null ? java.util.Map.of() : java.util.Map.copyOf(bankMaxByTenant);
            if (organisationTtl.isZero() || organisationTtl.isNegative() || bankMaxLifetime.isZero() || bankMaxLifetime.isNegative()
                    || bankMaxByTenant.values().stream().anyMatch(d -> d.isZero() || d.isNegative())) {
                throw new IllegalArgumentException("mandate request lifetimes must be positive");
            }
        }

        public Duration bankMax(String tenantId) {
            return bankMaxByTenant.getOrDefault(tenantId, bankMaxLifetime);
        }
    }


    /**
     * Firm FX quotes (#352). Rates are decimal strings, never floating-point numbers; fees are minor units of
     * {@code feeCurrency}, the currency of the account the customer pays from.
     *
     * @param quoteTtl    how long a quote is firm per service level, on the hub's clock, at most 180 seconds (default 60 seconds for
     *                    XB_PAYNOW, 120 for SWIFT; D-133)
     * @param feeCurrency the debit currency the fee table is in (default SGD); a quote for another debit currency is refused
     * @param rates       the pairs the hub quotes; default USD, EUR, GBP, AUD, INR, MYR and THB to SGD
     * @param fees        the fee of each fee option per service level, with an optional effective date. The default figures are
     *                    placeholders for a demo, not a price list (D-134): SWIFT OUR 35.00, SHA 15.00, BEN 0.00, PayNow SHA 0.50
     * @param caps        the most one payment to a corridor may convert to, in the debit currency; the corridor is the currency the
     *                    beneficiary receives, so one corridor's scheme limit changes alone (D-132). Default: INR, MYR and THB over
     *                    XB_PAYNOW, SGD 1,000.00 each
     * @param rounding    how the converted amount is rounded once, to the minor unit of the debit currency; default HALF_UP. A bank that
     *                    rounds against the customer so it is never short sets UP; the rate is the customer rate, not the mid rate
     * @param tenants     a whole table for a tenant that differs; a tenant not listed uses this one (fees are tenant configuration, D-134)
     */
    public record Fx(Map<String, Duration> quoteTtl, String feeCurrency, List<@Valid Rate> rates, List<@Valid Fee> fees,
                     List<@Valid Cap> caps, java.math.RoundingMode rounding, Map<String, Fx> tenants) {

        public Fx {
            rounding = rounding == null ? java.math.RoundingMode.HALF_UP : rounding;
            quoteTtl = quoteTtl == null || quoteTtl.isEmpty() ? Map.of("XB_PAYNOW", Duration.ofSeconds(60), "SWIFT", Duration.ofSeconds(120))
                    : Map.copyOf(quoteTtl);
            quoteTtl.forEach((level, ttl) -> {
                if (ttl == null || ttl.isNegative() || ttl.isZero() || ttl.compareTo(Duration.ofSeconds(180)) > 0) {
                    throw new IllegalArgumentException("quote-ttl of " + level + " must be 1 to 180 seconds");
                }
            });
            caps = caps == null ? List.of(new Cap("INR", "XB_PAYNOW", "SGD", 100_000), new Cap("MYR", "XB_PAYNOW", "SGD", 100_000),
                    new Cap("THB", "XB_PAYNOW", "SGD", 100_000)) : List.copyOf(caps);
            tenants = tenants == null ? Map.of() : Map.copyOf(tenants);
            feeCurrency = feeCurrency == null || feeCurrency.isBlank() ? "SGD" : feeCurrency;
            rates = rates == null || rates.isEmpty() ? List.of(new Rate("USD", "SGD", "1.34560000"),
                    new Rate("EUR", "SGD", "1.48200000"), new Rate("GBP", "SGD", "1.69300000"), new Rate("AUD", "SGD", "0.89100000"),
                    new Rate("INR", "SGD", "0.01610000", "SGD"), new Rate("MYR", "SGD", "0.30100000", "SGD"),
                    new Rate("THB", "SGD", "0.03760000", "SGD"))
                    : List.copyOf(rates);
            fees = fees == null || fees.isEmpty() ? List.of(new Fee("SWIFT", "OUR", 3500), new Fee("SWIFT", "SHA", 1500),
                    new Fee("SWIFT", "BEN", 0), new Fee("XB_PAYNOW", "SHA", 50)) : List.copyOf(fees);
        }

        /** The table for a tenant: its own when listed, else this one. */
        public Fx forTenant(String tenantId) {
            return tenants.getOrDefault(tenantId, this);
        }

        public Duration ttl(String serviceLevel) {
            return quoteTtl.getOrDefault(serviceLevel, Duration.ofSeconds(60));
        }
    }

    /**
     * One FX pair: one unit of {@code from} costs {@code rate} units of {@code to}. {@code displayBase} is the currency the bank
     * shows as one unit (D-138): {@code from} when null ("1 US$ = S$1.3412"), or {@code to} ("S$1 = Rs 63.72").
     */
    public record Rate(@NotBlank String from, @NotBlank String to, @NotBlank String rate, String displayBase) {

        public Rate(String from, String to, String rate) {
            this(from, to, rate, null);
        }
    }

    /**
     * The fee, in minor units of the fee currency, of one fee option (OUR, SHA or BEN) at one service level. When several rows
     * share a service level and option, the one with the latest {@code effectiveFrom} on or before the hub's business date holds.
     */
    public record Fee(@NotBlank String serviceLevel, @NotBlank String chargeBearer, long minor, java.time.LocalDate effectiveFrom) {

        public Fee(String serviceLevel, String chargeBearer, long minor) {
            this(serviceLevel, chargeBearer, minor, null);
        }
    }

    /**
     * The most one payment to a corridor may convert to, in minor units of {@code currency}, the debit currency. The corridor is
     * the currency the beneficiary receives ({@code *} for every corridor); {@code serviceLevel} narrows the cap to one route and
     * is null for every route. The most specific cap that matches holds.
     */
    public record Cap(@NotBlank String corridor, String serviceLevel, @NotBlank String currency, long maxMinor) {
    }

    /**
     * The tracking of an overseas payment (#353): once a SWIFT order reaches {@code ACSP}, each step is reported {@code after}
     * its offset on the hub's clock. Default: SENT at once, AT_INTERMEDIARY after one day, CREDITED after two.
     *
     * @param enabled turn tracking off
     * @param steps   the steps in order; the last step's agent is the creditor's bank when the order names a BIC
     */
    public record Tracking(boolean enabled, List<@Valid TrackStep> steps) {

        public Tracking {
            steps = steps == null || steps.isEmpty() ? List.of(new TrackStep("SENT", Duration.ZERO, null, null),
                    new TrackStep("AT_INTERMEDIARY", Duration.ofDays(1), "CITIUS33", "Citibank N.A."),
                    new TrackStep("CREDITED", Duration.ofDays(2), "BOFAUS3N", "Bank of America N.A.")) : List.copyOf(steps);
        }
    }

    /**
     * @param step     the step code
     * @param after    when it happens, from the moment the order reaches ACSP
     * @param agentBic the reporting bank's BIC; null for the simulated bank itself
     * @param agentName the reporting bank's name, or null
     */
    public record TrackStep(@NotBlank String step, Duration after, String agentBic, String agentName) {

        public TrackStep {
            after = after == null ? Duration.ZERO : after;
        }
    }

    /**
     * The link to the simulated core (#348): the hub checks the debtor's available balance there on submit (pattern A),
     * books a settled payment as a debit and a return or inbound credit as a credit, through the core simulator's control
     * API. Simulator-only; no bank profile sets it.
     *
     * @param enabled      turn the link on; false (the default) leaves the hub with no funds check and no booking
     * @param baseUrl      the base URL of {@code core-acl}, for example http://localhost:8091
     * @param timeout      connect and read timeout of each call to the core simulator
     * @param tokenUri     the token endpoint for the hub's service token; blank when the mesh authenticates calls itself
     * @param clientId     the service client; it needs {@code svc:core-acl.simulate} (and {@code svc:on-behalf} with
     *                     {@code allowed_tenants} for more than one tenant)
     * @param clientSecret the client secret, only from the environment ({@code ACL_SIMULATOR_CORE_LINK_CLIENT_SECRET})
     */
    public record CoreLink(boolean enabled, String baseUrl, Duration timeout, String tokenUri, String clientId, String clientSecret) {

        public CoreLink {
            timeout = timeout == null ? Duration.ofSeconds(2) : timeout;
        }
    }

    /**
     * @param type       MOBILE, NRIC, UEN, VPA or FOREIGN_MOBILE
     * @param value      the proxy, for example +6591234567
     * @param maskedName the name the customer sees before confirming
     * @param bankCode   the creditor's bank
     * @param registeredName the registered account name the scheme returns to the bank's server side, for screening; never shown to a
     *                   customer; null when the scheme returns none
     */
    public record Proxy(@NotBlank String type, @NotBlank String value, @NotBlank String maskedName, @NotNull String bankCode,
                        String registeredName) {
        @ConstructorBinding
        public Proxy(@NotBlank String type, @NotBlank String value, @NotBlank String maskedName, @NotNull String bankCode,
                     String registeredName) {
            this.type = type;
            this.value = value;
            this.maskedName = maskedName;
            this.bankCode = bankCode;
            this.registeredName = registeredName;
        }

        public Proxy(String type, String value, String maskedName, String bankCode) {
            this(type, value, maskedName, bankCode, null);
        }
    }
}
