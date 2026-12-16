package com.horus.bap.paymenthubacl.adapter.out.simulated;

import jakarta.validation.Valid;
import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.NotNull;
import java.time.Duration;
import java.time.ZoneId;
import java.util.List;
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
 */
@Validated
@ConfigurationProperties("acl.payment-hub.simulated")
public record SimulatedHubProperties(boolean controlEnabled, Boolean statusPush, Boolean honoursValidUntil, Boolean consumesHold,
                                     Duration stepDelay, Duration lateDelay, Duration recallDelay, Duration proxyLookupTtl,
                                     ZoneId zone, @Valid List<Proxy> proxies, String ownBankCode, @Valid CoreLink coreLink,
                                     @Valid Mandates mandates) {

    /** The shape before the mandate settings; every other value is the same. */
    public SimulatedHubProperties(boolean controlEnabled, Boolean statusPush, Boolean honoursValidUntil, Boolean consumesHold,
                                  Duration stepDelay, Duration lateDelay, Duration recallDelay, Duration proxyLookupTtl,
                                  ZoneId zone, List<Proxy> proxies, String ownBankCode, CoreLink coreLink) {
        this(controlEnabled, statusPush, honoursValidUntil, consumesHold, stepDelay, lateDelay, recallDelay, proxyLookupTtl, zone,
                proxies, ownBankCode, coreLink, null);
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
     */
    public record Proxy(@NotBlank String type, @NotBlank String value, @NotBlank String maskedName, @NotNull String bankCode) {
    }
}
