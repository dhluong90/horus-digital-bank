package com.horus.bap.payments.application.service;

import com.horus.bap.commons.web.ProblemException;
import com.horus.bap.commons.web.Ulid;
import com.horus.bap.payments.application.port.in.ProxyRegistrationUseCase;
import com.horus.bap.payments.application.port.out.CoreAccounts;
import com.horus.bap.payments.application.port.out.CustomerDirectory;
import com.horus.bap.payments.application.port.out.CustomerStepUp;
import com.horus.bap.payments.application.port.out.PaymentHub;
import com.horus.bap.payments.application.port.out.ProxyRegistrationEvents;
import com.horus.bap.payments.application.port.out.ProxyRegistrationStore;
import com.horus.bap.payments.application.port.out.ProxyRegistry;
import com.horus.bap.payments.application.port.out.Transactions;
import com.horus.bap.payments.domain.model.AccountFacts;
import com.horus.bap.payments.domain.model.ProxyRegistration;
import com.horus.bap.payments.domain.model.ProxyRegistration.Status;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.time.Clock;
import java.time.Instant;
import java.util.Base64;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.regex.Pattern;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

/**
 * PayNow registration. The customer is the one the caller acts for, never taken from a body. Order of work: the account and
 * the proxy are checked to be the customer's own, the customer's step-up is spent once (binding rebuilt here from the request,
 * never from what the app sent), then the hub is asked outside any transaction, then the registration and its event commit
 * together. Neither the token nor the full proxy value is stored or logged.
 */
public class ProxyRegistrationService implements ProxyRegistrationUseCase {

    private static final Logger LOG = LoggerFactory.getLogger(ProxyRegistrationService.class);
    private static final Pattern MOBILE = Pattern.compile("^\\+[1-9][0-9]{7,14}$");
    private static final Pattern NRIC = Pattern.compile("^[STFGM][0-9]{7}[A-Z]$");

    private final ProxyRegistrationStore store;
    private final ProxyRegistry registry;
    private final CustomerDirectory customers;
    private final CoreAccounts accounts;
    private final CustomerStepUp stepUp;
    private final ProxyRegistrationEvents events;
    private final Transactions tx;
    private final Clock clock;
    private final String registerAction;

    public ProxyRegistrationService(ProxyRegistrationStore store, ProxyRegistry registry, CustomerDirectory customers,
                                    CoreAccounts accounts, CustomerStepUp stepUp, ProxyRegistrationEvents events, Transactions tx,
                                    Clock clock, String registerAction) {
        this.store = store;
        this.registry = registry;
        this.customers = customers;
        this.accounts = accounts;
        this.stepUp = stepUp;
        this.events = events;
        this.tx = tx;
        this.clock = clock;
        this.registerAction = registerAction;
    }

    @Override
    public ProxyRegistration register(String tenantId, String customerId, String key, String proxyType, String proxyValue,
                                      String accountId, String stepUpToken, String correlationId) {
        String type = proxyType == null ? "" : proxyType.trim().toUpperCase(Locale.ROOT);
        String value = normalise(type, proxyValue);
        AccountFacts account = ownAccount(tenantId, customerId, accountId);
        boolean owned;
        String name;
        try {
            owned = customers.ownsProxy(tenantId, customerId, type, value);
            name = owned ? customers.holderName(tenantId, customerId) : null;
        } catch (CustomerDirectory.Unavailable e) {
            LOG.warn("proxy not registered: customer service unavailable ({})", e.getMessage());
            throw ProblemException.unavailable("CUSTOMER_UNAVAILABLE", "Your details could not be checked just now. Try again in a moment.");
        }
        if (!owned) {
            throw ProblemException.unprocessable("PROXY_NOT_OWNED", "Not your " + label(type),
                    "This " + label(type) + " is not the one the bank holds for you, so it cannot be linked.");
        }
        CustomerStepUp.Consumed used = spend(tenantId, customerId, key, stepUpToken, type, value, account.accountId());
        ProxyRegistry.RegisterOutcome outcome;
        try {
            outcome = registry.register(tenantId, hubKey(tenantId, "register", key), customerId, account.accountId(), name, type, value);
        } catch (PaymentHub.HubDown e) {
            LOG.warn("proxy not registered: hub unavailable ({})", e.getMessage());
            throw ProblemException.unavailable("HUB_UNAVAILABLE", "PayNow is not available just now. Try again in a moment.");
        }
        ProxyRegistry.Registered ok = switch (outcome) {
            case ProxyRegistry.Registered r -> r;
            case ProxyRegistry.RegisterRefused r -> throw refused(r.code(), type);
        };
        Instant now = clock.instant();
        ProxyRegistration registration = new ProxyRegistration(tenantId, Ulid.prefixed("ppr"), customerId, type,
                ProxyRegistration.mask(type, value), account.accountId(), ok.maskedName(), ok.hubRegistrationId(),
                used.authorisationRef(), Status.ACTIVE, ok.registeredAt() == null ? now : ok.registeredAt(), null);
        return tx.inTransaction(() -> {
            if (!store.insert(registration, now)) {
                LOG.warn("proxy not recorded: step-up {} was already used", used.authorisationRef());
                throw stepUpInvalid();
            }
            events.registered(registration, correlationId);
            return registration;
        });
    }

    @Override
    public List<ProxyRegistration> list(String tenantId, String customerId) {
        return store.active(tenantId, customerId);
    }

    @Override
    public void remove(String tenantId, String customerId, String key, String registrationId, String correlationId) {
        ProxyRegistration current = store.find(tenantId, customerId, registrationId)
                .filter(r -> r.status() == Status.ACTIVE)
                .orElseThrow(PROXY_NOT_FOUND::get);
        try {
            registry.remove(tenantId, hubKey(tenantId, "remove", key), customerId, current.hubRegistrationId());
        } catch (PaymentHub.HubDown e) {
            LOG.warn("proxy {} not removed: hub unavailable ({})", registrationId, e.getMessage());
            throw ProblemException.unavailable("HUB_UNAVAILABLE", "PayNow is not available just now. Try again in a moment.");
        }
        Instant now = clock.instant();
        tx.inTransaction(() -> {
            if (store.markRemoved(tenantId, customerId, registrationId, now)) {
                events.removed(current, correlationId);
            }
            return null;
        });
    }

    private static final java.util.function.Supplier<ProblemException> PROXY_NOT_FOUND = () -> ProblemException.notFound(
            "PROXY_REGISTRATION_NOT_FOUND", "There is no PayNow proxy like this for you.");

    /** The account must be the customer's own and open; any other account, existing or not, is "not found". */
    private AccountFacts ownAccount(String tenantId, String customerId, String accountId) {
        AccountFacts facts;
        try {
            facts = accounts.facts(tenantId, accountId).orElse(null);
        } catch (CoreAccounts.CoreUnavailable e) {
            throw ProblemException.unavailable("CORE_UNAVAILABLE", "Your account could not be checked just now. Try again in a moment.");
        }
        if (facts == null || !customerId.equals(facts.partyId())) {
            throw ProblemException.notFound("ACCOUNT_NOT_FOUND", "There is no account " + accountId + " for you.");
        }
        if (!"ACTIVE".equals(facts.status())) {
            throw ProblemException.unprocessable("ACCOUNT_NOT_ACTIVE", "Account not open",
                    "PayNow can only be linked to an active account.");
        }
        return facts;
    }

    private CustomerStepUp.Consumed spend(String tenantId, String customerId, String key, String token, String type, String value,
                                          String accountId) {
        Map<String, String> binding = new LinkedHashMap<>();
        binding.put("proxyType", type);
        binding.put("proxyValue", value);
        binding.put("accountId", accountId);
        CustomerStepUp.Outcome outcome;
        try {
            outcome = stepUp.consume(tenantId, customerId, consumeKey(tenantId, customerId, key), token, registerAction, binding);
        } catch (CustomerStepUp.Unavailable e) {
            LOG.warn("proxy not registered: iam step-up unavailable ({})", e.getMessage());
            throw ProblemException.unavailable("STEP_UP_UNAVAILABLE",
                    "The step-up could not be checked; nothing was registered. Repeat the call with the same key.");
        }
        return switch (outcome) {
            case CustomerStepUp.Consumed c -> c;
            case CustomerStepUp.Refused r -> {
                LOG.info("proxy not registered: iam refused the step-up ({})", r.code());
                throw stepUpInvalid();
            }
        };
    }

    private static ProblemException refused(String code, String type) {
        return switch (code) {
            case "PROXY_ALREADY_REGISTERED" -> ProblemException.conflict(code,
                    "This " + label(type) + " is already linked to a PayNow account at this bank. Remove it first to link it again.");
            case "PROXY_REGISTERED_AT_OTHER_BANK" -> ProblemException.conflict(code,
                    "This " + label(type) + " is linked to PayNow at another bank. Remove it there first, then link it here.");
            default -> ProblemException.unprocessable("PROXY_REGISTRATION_REFUSED", "Registration refused",
                    "PayNow did not accept this registration.");
        };
    }

    private static String normalise(String type, String raw) {
        String v = raw == null ? "" : raw.trim().replace(" ", "");
        return switch (type) {
            case "MOBILE" -> {
                if (!MOBILE.matcher(v).matches()) {
                    throw ProblemException.validation("proxyValue", "must be a mobile number in E.164, for example +6591234567");
                }
                yield v;
            }
            case "NRIC" -> {
                String upper = v.toUpperCase(Locale.ROOT);
                if (!NRIC.matcher(upper).matches()) {
                    throw ProblemException.validation("proxyValue", "must be nine characters, for example S1234567D");
                }
                yield upper;
            }
            case "UEN" -> throw ProblemException.unprocessable("PROXY_TYPE_NOT_SUPPORTED", "Proxy type not supported",
                    "Only a mobile number or NRIC can be linked here.");
            default -> throw ProblemException.validation("proxyType", "must be MOBILE or NRIC");
        };
    }

    private static String label(String type) {
        return "NRIC".equals(type) ? "NRIC" : "mobile number";
    }

    private static ProblemException stepUpInvalid() {
        return ProblemException.unprocessable("STEP_UP_INVALID", "Step-up not accepted",
                "The customer's step-up does not approve this registration. Ask the customer to confirm again.");
    }

    static String consumeKey(String tenantId, String customerId, String key) {
        return "pay-proxy-" + digest(tenantId, customerId, key);
    }

    static String hubKey(String tenantId, String operation, String key) {
        return "prx-" + operation.charAt(0) + "-" + digest(tenantId, operation, key);
    }

    private static String digest(String... parts) {
        try {
            byte[] d = MessageDigest.getInstance("SHA-256").digest(String.join("\n", parts).getBytes(StandardCharsets.UTF_8));
            return Base64.getUrlEncoder().withoutPadding().encodeToString(d).substring(0, 43);
        } catch (NoSuchAlgorithmException e) {
            throw new IllegalStateException("SHA-256 is not available", e);
        }
    }
}
