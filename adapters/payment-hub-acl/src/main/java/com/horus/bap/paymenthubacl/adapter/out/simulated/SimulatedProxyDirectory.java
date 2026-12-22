package com.horus.bap.paymenthubacl.adapter.out.simulated;

import com.horus.bap.commons.web.Ulid;
import com.horus.bap.paymenthubacl.application.port.out.PaymentHubBackend.AlreadyRegistered;
import com.horus.bap.paymenthubacl.application.port.out.PaymentHubBackend.NotOwned;
import com.horus.bap.paymenthubacl.application.port.out.PaymentHubBackend.ProxyRegistration;
import com.horus.bap.paymenthubacl.application.port.out.PaymentHubBackend.ProxyRegistrationRequest;
import com.horus.bap.paymenthubacl.application.port.out.PaymentHubBackend.Registered;
import com.horus.bap.paymenthubacl.application.port.out.PaymentHubBackend.RegisteredAtOtherBank;
import com.horus.bap.paymenthubacl.application.port.out.PaymentHubBackend.RegistrationNotFound;
import com.horus.bap.paymenthubacl.application.port.out.PaymentHubBackend.RegistrationOutcome;
import com.horus.bap.paymenthubacl.application.port.out.PaymentHubBackend.RemovalOutcome;
import com.horus.bap.paymenthubacl.application.port.out.PaymentHubBackend.Removed;
import java.time.Clock;
import java.time.Instant;
import java.util.Arrays;
import java.util.Comparator;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Objects;
import java.util.Optional;
import java.util.concurrent.ConcurrentHashMap;
import java.util.stream.Collectors;

/**
 * The PayNow directory of the {@code simulated} hub, one per tenant. It starts from the seeded entries of
 * {@code acl.payment-hub.simulated.proxies}; registrations, removals and the control API change it while it runs, and
 * a reset restores the seed. A proxy is held once in the whole scheme: an entry whose bank is
 * {@code own-bank-code} is held at this bank, any other at another participant.
 */
final class SimulatedProxyDirectory {

    /** One directory entry; the registration fields are set only for a registration made through this bank. */
    record Entry(String type, String value, String maskedName, String bankCode, String registrationId, String customerId,
                 String accountId, Instant registeredAt, String registeredName) {

        Entry(String type, String value, String maskedName, String bankCode, String registrationId, String customerId,
              String accountId, Instant registeredAt) {
            this(type, value, maskedName, bankCode, registrationId, customerId, accountId, registeredAt, null);
        }

        Entry renamed(String name, String bank, String registered) {
            return new Entry(type, value, name, bank, registrationId, customerId, accountId, registeredAt,
                    registered == null ? registeredName : registered);
        }

        ProxyRegistration registration() {
            return new ProxyRegistration(registrationId, type, value, customerId, accountId, maskedName, registeredAt);
        }
    }

    private final List<SimulatedHubProperties.Proxy> seed;
    private final String ownBankCode;
    private final Clock clock;
    private final Map<String, Map<String, Entry>> tenants = new ConcurrentHashMap<>();

    SimulatedProxyDirectory(List<SimulatedHubProperties.Proxy> seed, String ownBankCode, Clock clock) {
        this.seed = List.copyOf(seed);
        this.ownBankCode = Objects.requireNonNull(ownBankCode);
        this.clock = clock;
    }

    private Map<String, Entry> directory(String tenantId) {
        return tenants.computeIfAbsent(tenantId, t -> {
            Map<String, Entry> d = new LinkedHashMap<>();
            seed.forEach(p -> d.put(key(p.type(), p.value()),
                    new Entry(p.type(), normalise(p.type(), p.value()), p.maskedName(), p.bankCode(), null, null, null, null, p.registeredName())));
            return d;
        });
    }

    Optional<Entry> lookup(String tenantId, String type, String value) {
        Map<String, Entry> d = directory(tenantId);
        synchronized (d) {
            return Optional.ofNullable(d.get(key(type, value)));
        }
    }

    RegistrationOutcome register(String tenantId, ProxyRegistrationRequest r) {
        Map<String, Entry> d = directory(tenantId);
        synchronized (d) {
            Entry held = d.get(key(r.proxyType(), r.proxyValue()));
            if (held != null) {
                return ownBankCode.equals(held.bankCode()) ? new AlreadyRegistered() : new RegisteredAtOtherBank();
            }
            Entry e = new Entry(r.proxyType(), normalise(r.proxyType(), r.proxyValue()), mask(r.accountHolderName()), ownBankCode,
                    Ulid.prefixed("prx"), r.customerId(), r.accountId(), clock.instant(), r.accountHolderName().trim());
            d.put(key(e.type(), e.value()), e);
            return new Registered(e.registration());
        }
    }

    List<ProxyRegistration> registrations(String tenantId, String customerId) {
        Map<String, Entry> d = directory(tenantId);
        synchronized (d) {
            return d.values().stream()
                    .filter(e -> e.registrationId() != null && e.customerId().equals(customerId))
                    .sorted(Comparator.comparing(Entry::registeredAt))
                    .map(Entry::registration)
                    .collect(Collectors.toList());
        }
    }

    RemovalOutcome remove(String tenantId, String registrationId, String customerId) {
        Map<String, Entry> d = directory(tenantId);
        synchronized (d) {
            Optional<Map.Entry<String, Entry>> found = d.entrySet().stream()
                    .filter(x -> registrationId.equals(x.getValue().registrationId())).findFirst();
            if (found.isEmpty()) {
                return new RegistrationNotFound();
            }
            if (!found.get().getValue().customerId().equals(customerId)) {
                return new NotOwned();
            }
            d.remove(found.get().getKey());
            return new Removed();
        }
    }

    /**
     * Control API: changes the name (and, when given, the bank) of an entry, or adds one. A changed name makes the next
     * lookup disagree with an earlier one, which is how the channel's name-mismatch stop is shown.
     *
     * @return true when the entry was added, false when an existing one was changed
     */
    boolean set(String tenantId, String type, String value, String maskedName, String bankCode) {
        return set(tenantId, type, value, maskedName, bankCode, null);
    }

    boolean set(String tenantId, String type, String value, String maskedName, String bankCode, String registeredName) {
        Map<String, Entry> d = directory(tenantId);
        synchronized (d) {
            String k = key(type, value);
            Entry old = d.get(k);
            if (old != null) {
                d.put(k, old.renamed(maskedName, bankCode == null ? old.bankCode() : bankCode, registeredName));
                return false;
            }
            if (bankCode == null) {
                throw new IllegalArgumentException("bankCode is required for a new entry");
            }
            d.put(k, new Entry(type, normalise(type, value), maskedName, bankCode, null, null, null, null, registeredName));
            return true;
        }
    }

    void reset(String tenantId) {
        tenants.remove(tenantId);
    }

    /** "Satish Kumar" becomes "S***** K****": the first letter of each word, the rest starred, as the scheme shows it. */
    static String mask(String fullName) {
        return Arrays.stream(fullName.trim().split("\\s+"))
                .map(w -> w.substring(0, 1).toUpperCase(Locale.ROOT) + "*".repeat(w.length() - 1))
                .collect(Collectors.joining(" "));
    }

    private static String key(String type, String value) {
        return type + "|" + normalise(type, value);
    }

    /** NRIC/FIN and UEN are compared without case; a mobile without spaces. */
    private static String normalise(String type, String value) {
        String v = value.strip();
        return "MOBILE".equals(type) || "FOREIGN_MOBILE".equals(type) ? v.replace(" ", "") : v.toUpperCase(Locale.ROOT);
    }
}
