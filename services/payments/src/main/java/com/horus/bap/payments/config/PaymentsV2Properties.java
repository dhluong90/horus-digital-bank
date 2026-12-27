package com.horus.bap.payments.config;

import jakarta.validation.Valid;
import jakarta.validation.constraints.Min;
import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.NotEmpty;
import jakarta.validation.constraints.NotNull;
import jakarta.validation.constraints.Pattern;
import com.horus.bap.commons.money.Money;
import java.time.Duration;
import java.util.List;
import java.util.Map;
import org.springframework.boot.context.properties.ConfigurationProperties;
import org.springframework.boot.context.properties.bind.ConstructorBinding;
import org.springframework.boot.context.properties.bind.DefaultValue;
import org.springframework.validation.annotation.Validated;

/**
 * Payment Order v2 settings (#274). The payment types, service levels and deadlines mirror the bank profile
 * ({@code profiles/<bank>/profile.yaml}: {@code paymentTypes}, {@code serviceLevels}, {@code hubSubmission}, {@code holds}).
 *
 * @param paymentTypes  payment type code to its hub settings; a code not listed answers 422 PAYMENT_TYPE_UNKNOWN
 * @param validUntil    receipt deadline sent to the hub per service level, counted from submission (D-083)
 * @param defaultValidUntil receipt deadline for a service level not listed in {@code validUntil}
 * @param clockSkewGrace grace after validUntil before a "not found" from the hub may be final (D-083)
 * @param holds         channel holds through core-acl (D-080)
 * @param hub           the payment-hub-acl endpoint
 * @param core          the core-acl endpoint
 * @param iam           the iam endpoint, for spending the customer's step-up when an order is signed (#381)
 * @param customer      the customer endpoint, for checking a PayNow proxy is the customer's own (#295), reading a payee and recording its first signed payment (#294)
 * @param stepUp        how an order signature is checked against the customer's step-up (#381, ADR-0010)
 * @param serviceAuth   the client-credentials sign-in of payments to the ACLs (client {@code payments-svc})
 * @param hubEvents     the consumer of payment-hub-acl events
 * @param balances      the balances query for the customer app (D-098)
 */
@Validated
@ConfigurationProperties("payments.v2")
public record PaymentsV2Properties(@NotEmpty Map<String, @Valid PaymentType> paymentTypes,
                                   @NotNull Map<String, Duration> validUntil,
                                   @NotNull @DefaultValue("PT15M") Duration defaultValidUntil,
                                   @NotNull @DefaultValue("PT60S") Duration clockSkewGrace,
                                   @Valid @NotNull @DefaultValue Holds holds,
                                   @Valid @NotNull @DefaultValue Endpoint hub,
                                   @Valid @NotNull @DefaultValue Endpoint core,
                                   @Valid @NotNull @DefaultValue Endpoint iam,
                                   @Valid @NotNull @DefaultValue Endpoint customer,
                                   @Valid @NotNull @DefaultValue StepUp stepUp,
                                   @Valid @NotNull @DefaultValue ServiceAuth serviceAuth,
                                   @Valid @NotNull @DefaultValue HubEvents hubEvents,
                                   @Valid @NotNull @DefaultValue Balances balances) {

    public PaymentsV2Properties {
        if (paymentTypes != null) {
            paymentTypes.forEach((type, cfg) -> {
                if (cfg != null && cfg.proxyMethods() != null && cfg.proxyMethods().isEmpty()) {
                    throw new IllegalArgumentException("payments.v2.payment-types." + type + ".proxy-methods is empty: list the PayNow kinds"
                            + " the type takes or leave the setting out so that it takes none");
                }
            });
        }
    }

    /**
     * @param serviceLevel          the hub service level the type is submitted with (INSTANT, GIRO, HIGH_VALUE, XB_PAYNOW, SWIFT)
     * @param active                false switches the type off (422 PAYMENT_TYPE_INACTIVE)
     * @param nameCheck             profile {@code nameCheck}: REQUIRED means a PROXY creditor needs a resolve-mode lookup of the order's
     *                              party (422 NAME_CHECK_REQUIRED otherwise); OPTIONAL accepts any lookup of that party
     * @param signatureRequiredFrom amount and currency, such as {@code 1000.00 SGD}, from which {@code :authorise} refuses an
     *                              order without the customer's signed step-up (409 CONTROL_OUTCOME_MISSING); omitted leaves the
     *                              decision to the orchestrator's {@code pay-step-up} rule set. Keep it at or below the rule
     *                              set's amount threshold for the type.
     * @param schedule              profile {@code schedule}: NONE refuses a future date, ONE_OFF accepts a future date, RECURRING
     *                              also accepts {@code schedule.recurrence} (422 SCHEDULE_NOT_ALLOWED otherwise)
     * @param proxyMethods          profile {@code methods} of the type that are PayNow kinds: any of PAYNOW_MOBILE, PAYNOW_NRIC,
     *                              PAYNOW_UEN and SGQR. A PROXY creditor whose name check is of another kind is refused with 422
     *                              PROXY_KIND_NOT_ALLOWED (#695). Omitted, the type takes no PayNow payee; an empty list stops the
     *                              start, so it can never open the type
     */
    public record PaymentType(@NotBlank String serviceLevel, @DefaultValue("true") boolean active,
                              @NotNull @Pattern(regexp = "REQUIRED|OPTIONAL") @DefaultValue("OPTIONAL") String nameCheck,
                              @Pattern(regexp = "^[0-9]+(\\.[0-9]+)? [A-Z]{3}$") String signatureRequiredFrom,
                              @NotNull @Pattern(regexp = "NONE|ONE_OFF|RECURRING") @DefaultValue("NONE") String schedule,
                              List<@NotBlank @Pattern(regexp = "PAYNOW_MOBILE|PAYNOW_NRIC|PAYNOW_UEN|SGQR") String> proxyMethods) {

        /** The type without a schedule setting (NONE): for tests and callers that predate scheduling. */
        public PaymentType(String serviceLevel, boolean active, String nameCheck, String signatureRequiredFrom) {
            this(serviceLevel, active, nameCheck, signatureRequiredFrom, "NONE", null);
        }

        /** The type without a list of PayNow kinds: it takes every kind. */
        public PaymentType(String serviceLevel, boolean active, String nameCheck, String signatureRequiredFrom, String schedule) {
            this(serviceLevel, active, nameCheck, signatureRequiredFrom, schedule, null);
        }

        /**
         * Startup guard: an omitted floor means none; a floor that is set must be a positive amount in a known currency, so a
         * bad override stops the service instead of loosening the control.
         */
        @ConstructorBinding
        public PaymentType {
            proxyMethods = proxyMethods == null ? null : List.copyOf(proxyMethods);
            if (signatureRequiredFrom != null) {
                String[] parts = signatureRequiredFrom.trim().split(" ");
                if (parts.length != 2) {
                    throw new IllegalArgumentException("signature-required-from must be '<amount> <CCY>' or omitted, was '"
                            + signatureRequiredFrom + "'");
                }
                Money floor;
                try {
                    floor = Money.of(parts[1], parts[0]);
                } catch (RuntimeException e) {
                    throw new IllegalArgumentException("signature-required-from '" + signatureRequiredFrom
                            + "' has an unknown currency or amount", e);
                }
                if (floor.isNegative() || floor.isZero()) {
                    throw new IllegalArgumentException("signature-required-from must be positive, was '" + signatureRequiredFrom + "'");
                }
            }
        }

        public boolean nameCheckRequired() {
            return "REQUIRED".equals(nameCheck);
        }

        /** The floor as money, or null when the type has none. */
        public Money signatureFloor() {
            if (signatureRequiredFrom == null) {
                return null;
            }
            String[] parts = signatureRequiredFrom.trim().split(" ");
            return Money.of(parts[1], parts[0]);
        }
    }

    /**
     * @param pattern         A: the hub checks funds and no channel hold is placed (default); B: payments places a hold
     *                        through core-acl at authorisation and releases it on failure or when the hub cannot consume it
     * @param ttl             how long a channel hold lives in the core before it expires by itself
     * @param releaseInterval how often holds due for release are looked for (pattern B)
     * @param releaseBatch    how many holds one run releases at most
     * @param releaseLease    how long one replica owns a claimed hold before another may claim it again
     */
    public record Holds(@NotBlank @DefaultValue("A") String pattern, @NotNull @DefaultValue("PT2H") Duration ttl,
                        @NotNull @DefaultValue("PT5S") Duration releaseInterval, @Min(1) @DefaultValue("50") int releaseBatch,
                        @NotNull @DefaultValue("PT1M") Duration releaseLease) {
        public boolean channelHolds() {
            return "B".equalsIgnoreCase(pattern);
        }
    }

    /**
     * @param url            base URL; blank in a test that replaces the client
     * @param connectTimeout time to open the connection
     * @param readTimeout    time to wait for the answer; above the ACL's own 5 s hub timeout so its 504 arrives first
     */
    public record Endpoint(@DefaultValue("") String url, @NotNull @DefaultValue("PT2S") Duration connectTimeout,
                           @NotNull @DefaultValue("PT8S") Duration readTimeout) {
    }

    /**
     * @param orderSignAction     the iam step-up action an order signature consumes; must be in iam's action list
     * @param proxyRegisterAction the iam step-up action a PayNow registration consumes (#295); its binding is proxyType,
     *                            proxyValue and accountId, rebuilt from the request
     */
    public record StepUp(@NotBlank @DefaultValue("PAYMENT_ORDER_SIGN") String orderSignAction,
                         @NotBlank @DefaultValue("PROXY_REGISTER") String proxyRegisterAction) {
    }

    /**
     * @param tokenUri     token endpoint of the realm; blank turns service sign-in off
     * @param clientId     the client of this service in the realm
     * @param clientSecret its secret, from the environment only
     * @param iamScope     scopes asked for the token sent to iam only (spend a step-up on behalf of a customer)
     * @param customerScope scopes asked for the token sent to the customer service only (acting on behalf of a customer)
     */
    public record ServiceAuth(@DefaultValue("") String tokenUri, @DefaultValue("payments-svc") String clientId,
                              @DefaultValue("") String clientSecret,
                              @DefaultValue("svc:iam.step-up.consume svc:iam.read svc:on-behalf") @jakarta.validation.constraints.NotBlank String iamScope,
                              @DefaultValue("svc:customer.read svc:customer.payee.first-payment svc:on-behalf")
                              @jakarta.validation.constraints.NotBlank String customerScope) {
    }

    /**
     * @param consumerEnabled reads payment-hub-acl events when true
     * @param topic           the ACL's topic
     * @param groupId         consumer group of this service
     */
    public record HubEvents(@DefaultValue("false") boolean consumerEnabled,
                            @NotBlank @DefaultValue("payment-hub-acl.events.v1") String topic,
                            @NotBlank @DefaultValue("payments") String groupId) {
    }

    /**
     * @param deadline        the longest one balances query may take; when it passes, the query is 503 CORE_UNAVAILABLE
     *                        with no balance and does not say which account ids were slow
     * @param coreConcurrency the most per-id core reads in flight on one replica, shared by all balances queries
     */
    public record Balances(@NotNull @DefaultValue("PT5S") Duration deadline,
                           @Min(1) @DefaultValue("8") int coreConcurrency) {
    }
}
