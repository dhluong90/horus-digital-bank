package com.horus.bap.payments.config;

import jakarta.validation.Valid;
import jakarta.validation.constraints.Min;
import jakarta.validation.constraints.NotNull;
import java.time.Duration;
import java.util.Map;
import java.util.Set;
import org.springframework.boot.context.properties.ConfigurationProperties;
import org.springframework.boot.context.properties.bind.DefaultValue;
import org.springframework.validation.annotation.Validated;

/**
 * Proxy and QR lookup controls (#364, contract {@code createProxyLookup}).
 *
 * @param validity  how long a lookup stays usable before it must be made again; at most 24 hours (contract cap of 86400 s)
 * @param rateLimit the lookup budget of one party, against enumeration of registered proxies
 * @param methods   the {@code PROXY_DIRECTORY} methods of the bank profile ({@code methods.*.proxyType}): method code to the proxy
 *                  type sent to the hub; a method not listed answers 422 PAYMENT_METHOD_UNKNOWN in resolve mode
 * @param onUsBankCodes bank codes of this bank; a proxy the hub resolves to one of them is on-us
 * @param qrMethods the {@code QR_DECODER} methods of the bank profile ({@code methods.*.resolveWith}): QR method code to the map from
 *                  the proxy type found in the payload to the directory method that resolves it (#293); a proxy type with no
 *                  entry answers 422 QR_PROXY_TYPE_UNSUPPORTED
 * @param renewal   the second look at the payee of a released payment, just before it is sent (#701)
 */
@Validated
@ConfigurationProperties("payments.proxy-lookup")
public record ProxyLookupProperties(@NotNull @DefaultValue("PT15M") Duration validity,
                                    @Valid @NotNull @DefaultValue RateLimit rateLimit,
                                    @NotNull @DefaultValue Map<String, String> methods,
                                    @NotNull @DefaultValue Set<String> onUsBankCodes,
                                    @NotNull @DefaultValue Map<String, Map<String, String>> qrMethods,
                                    @Valid @NotNull @DefaultValue Renewal renewal) {

    /** The contract caps a lookup's validity at 86400 seconds. */
    public static final Duration MAX_VALIDITY = Duration.ofSeconds(86_400);

    public ProxyLookupProperties {
        if (validity != null && (validity.isNegative() || validity.isZero() || validity.compareTo(MAX_VALIDITY) > 0)) {
            throw new IllegalArgumentException("payments.proxy-lookup.validity must be above zero and at most PT24H");
        }
    }

    /**
     * @param window no new question to the hub starts this long after the first one; see {@link #requireAnswerInTime}
     * @param pause  time between two questions when the hub did not answer
     */
    public record Renewal(@NotNull @DefaultValue("PT6S") Duration window, @NotNull @DefaultValue("PT2S") Duration pause) {
        private static final Duration MAX_WINDOW = Duration.ofSeconds(10);
        /** Two seconds below the 20 s after which the payment process hands an unsent payment to a person (HUB_STATUS_TIMEOUT). */
        private static final Duration MAX_TOTAL = Duration.ofSeconds(18);

        public Renewal {
            if (window != null && (window.isNegative() || window.isZero() || window.compareTo(MAX_WINDOW) > 0)) {
                throw new IllegalArgumentException("payments.proxy-lookup.renewal.window must be above zero and at most PT10S");
            }
            if (window != null && pause != null && (pause.toMillis() < 100 || pause.compareTo(window) >= 0)) {
                throw new IllegalArgumentException("payments.proxy-lookup.renewal.pause must be at least PT0.1S and below the window");
            }
        }

        /**
         * The last question may start at the end of the window and take a whole hub call. If that outlasts the wait of the payment process, a
         * person is shown an unsent payment that is still being sent. Refuses to start on such a setting.
         */
        public void requireAnswerInTime(Duration hubConnectTimeout, Duration hubReadTimeout) {
            Duration total = window.plus(hubConnectTimeout).plus(hubReadTimeout);
            if (total.compareTo(MAX_TOTAL) > 0) {
                throw new IllegalStateException("payments.proxy-lookup.renewal.window plus the hub's connect and read timeout is " + total
                        + "; it must be at most " + MAX_TOTAL + ", or the payment process stops waiting first");
            }
        }
    }

    /**
     * @param maxLookups lookups one party may make in one window, counted per tenant; the next one answers 429
     * @param tenantMaxLookups lookups all parties of one tenant may make in one window together (#390); the next one answers 429
     * @param maxRechecksPerOrder how many times one order may re-check its proxy payee at the hub on submit (#384); the next
     *                           submit is refused with 409 and no hub call
     * @param window     length of the fixed counting window
     * @param tenantMaxSavedPayeeReads names the services may read for saved payees in one window, all customers of a tenant together (#744);
     *                           the next one answers 429 and the customer is asked to try again
     * @param tenantMaxPlanReads the same for payments of plans, counted apart; the plan is tried again the same day
     */
    public record RateLimit(@Min(1) @DefaultValue("10") int maxLookups,
                           @Min(1) @DefaultValue("1000") int tenantMaxLookups, @NotNull @DefaultValue("PT1M") Duration window,
                           @Min(1) @DefaultValue("3") int maxRechecksPerOrder,
                           @Min(1) @DefaultValue("1000") int tenantMaxSavedPayeeReads,
                           @Min(1) @DefaultValue("1000") int tenantMaxPlanReads) {
        public RateLimit {
            if (window != null && window.toSeconds() < 1) {
                throw new IllegalArgumentException("payments.proxy-lookup.rate-limit.window must be at least one second");
            }
        }
    }
}
