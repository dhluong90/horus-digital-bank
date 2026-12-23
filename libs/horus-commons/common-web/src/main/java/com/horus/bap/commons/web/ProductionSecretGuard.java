package com.horus.bap.commons.web;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.util.Arrays;
import java.util.HexFormat;
import java.util.List;
import java.util.Locale;
import java.util.Set;
import java.util.TreeSet;
import com.horus.bap.commons.web.mtls.DevCertificateCheck;
import org.springframework.core.env.ConfigurableEnvironment;
import org.springframework.core.env.EnumerablePropertySource;
import org.springframework.core.env.Environment;
import org.springframework.core.env.PropertySource;

/**
 * Refuses to start while a secret still holds a known dev or demo value (#132).
 *
 * <p><b>Fails closed.</b> The guard runs unless a dev, demo or simulator profile is explicitly active, so no profile,
 * {@code staging}, {@code uat}, {@code live} or any unknown profile is checked. A production-like profile beside a dev
 * profile is checked too. Nothing in the environment can switch it off: the profile lists, the known values and the markers
 * are constants of this class (the environment it checks is the one an attacker or a mistake could change).
 *
 * <p><b>Positive identification.</b> Every setting is scanned, whatever it is called: a value that is on
 * {@link #KNOWN_DEV_SECRETS}, holds one of those values as a delimited part (a JDBC URL {@code password=horus-demo}, a JAAS
 * {@code password="horus-demo";}), or carries a dev marker is refused. A setting whose last name token is a secret word is also
 * refused when empty or shorter than {@link #MIN_SECRET_LENGTH}.
 * A key file named by a {@code ...keys-file} setting is read and refused when it carries a dev marker or a known dev key.
 * {@code horus.security.enabled=false} is refused. With {@code horus.mtls.enabled=true}, a key or trust store holding a
 * certificate of {@code tools/gen-dev-mtls-certs.sh} ({@code OU=DEV-ONLY}) is refused, see {@link DevCertificateCheck} (#575).
 * The message names the setting, never the value or the file path.
 *
 * <p>This is a safety net, not a secret policy: a weak secret of 12 characters or more that is not on the list passes. Keycloak's
 * own admin password and the client secrets of the demo realm are not settings of a service, so the guard does not see them; it
 * covers only the service's own copy of a secret (docs/THREAT-MODEL.md, R-06). {@link ProductionSecretGuardListener} runs it when
 * the environment is prepared, before any bean is created and before Flyway or a datasource connects.
 */
public final class ProductionSecretGuard {

    static final Set<String> DEV_PROFILES = Set.of("dev", "demo", "simulator");
    static final Set<String> PRODUCTION_LIKE_PROFILES = Set.of("prod", "production", "live", "staging", "uat", "preprod");
    static final int MIN_SECRET_LENGTH = 12;

    /** Every secret default of the compose stack, the application files and the demo scripts. A drift test checks compose against it. */
    static final Set<String> KNOWN_DEV_SECRETS = Set.of(
            "horus-demo", "horus-admin-demo", "admin-demo", "horus-services-demo", "horus-customer-bff-demo",
            "horus-customer-bff-svc-demo", "horus-payments-bff-svc-demo", "horus-payments-svc-demo", "horus-customer-svc-demo",
            "horus-acl-link-demo", "horus-acl-demo", "Satish-demo-1", "Rohan-demo-1", "Aisha-demo-1", "Daniel-demo-1", "Mei-demo-1",
            "ops-demo-1", "Maker-demo-1", "Checker-demo-1", "horus-demo-step-up-binding-key-change-me",
            "horus-demo-bill-reference-key-change-me", "horus-demo-process-bill-reference-key-change-me",
            "demo-rescreen-hash-key-NOT-A-SECRET", "demo-nric-key-bank-a-NOT-A-SECRET");

    /** Words inside a value or a key file that mark it as dev material. */
    static final List<String> DEV_MARKERS = List.of("not-a-secret", "change-me", "dev-only", "dev and demo keys only", "test keys only");

    /** SHA-256 of the base64 key values committed as test keys (creditor-keys-test.properties). */
    static final Set<String> KNOWN_DEV_KEY_FINGERPRINTS = Set.of(
            "b1865ee0979d5db110429041de0db256605520b53670613fe665875514054b76",
            "43f2b2a7161c3be1f554e71a6c26cfb5a2b72377d3bebcb81397ea2c51f9dfe1");

    private static final Set<String> STRONG_LAST_TOKENS = Set.of("password", "passwd", "passphrase", "secret", "key", "pepper", "salt",
            "credential", "credentials", "hmac");
    private static final String SECURITY_SWITCH = "horus.security.enabled";

    private ProductionSecretGuard() {
    }

    public static void check(Environment env) {
        if (!guarded(env.getActiveProfiles())) {
            return;
        }
        Set<String> offenders = new TreeSet<>();
        if (env instanceof ConfigurableEnvironment configurable) {
            for (PropertySource<?> source : configurable.getPropertySources()) {
                if (source instanceof EnumerablePropertySource<?> enumerable) {
                    for (String name : enumerable.getPropertyNames()) {
                        inspect(env, name, offenders);
                    }
                }
            }
        }
        if ("false".equalsIgnoreCase(valueOf(env, SECURITY_SWITCH))) {
            offenders.add(SECURITY_SWITCH);
        }
        offenders.addAll(DevCertificateCheck.offenders(env));
        if (!offenders.isEmpty()) {
            throw new IllegalStateException("The service refuses to start here with demo or empty secrets, dev certificates or with "
                    + "security switched off. "
                    + "Set a real value from the secret store for: " + String.join(", ", offenders) + ".");
        }
    }

    static boolean guarded(String[] activeProfiles) {
        var active = Arrays.stream(activeProfiles).map(p -> p.toLowerCase(Locale.ROOT)).toList();
        boolean dev = active.stream().anyMatch(DEV_PROFILES::contains);
        boolean productionLike = active.stream().anyMatch(PRODUCTION_LIKE_PROFILES::contains);
        return !dev || productionLike;
    }

    private static void inspect(Environment env, String name, Set<String> offenders) {
        List<String> tokens = tokens(name);
        if (isKeyFileSetting(tokens)) {
            String path = valueOf(env, name);
            if (path != null && !path.isBlank() && !keyFileIsClean(path.trim())) {
                offenders.add(name);
            }
            return;
        }
        String value = valueOf(env, name);
        if (value == null) {
            return;
        }
        boolean strong = STRONG_LAST_TOKENS.contains(tokens.isEmpty() ? "" : tokens.get(tokens.size() - 1));
        if (isDevValue(value) || (strong && value.trim().length() < MIN_SECRET_LENGTH)) {
            offenders.add(name);
        }
    }

    /** True when the value is a known dev secret, holds one as a delimited part, or carries a dev marker. */
    static boolean isDevValue(String value) {
        if (KNOWN_DEV_SECRETS.contains(value)) {
            return true;
        }
        String lower = value.toLowerCase(Locale.ROOT);
        if (DEV_MARKERS.stream().anyMatch(lower::contains)) {
            return true;
        }
        for (String secret : KNOWN_DEV_SECRETS) {
            for (int at = value.indexOf(secret); at >= 0; at = value.indexOf(secret, at + 1)) {
                int end = at + secret.length();
                if ((at == 0 || !isWordChar(value.charAt(at - 1))) && (end == value.length() || !isWordChar(value.charAt(end)))) {
                    return true;
                }
            }
        }
        return false;
    }

    /** Letters, digits and the joiners of a host name or an identifier: a known value inside such a run is a different word. */
    private static boolean isWordChar(char c) {
        return Character.isLetterOrDigit(c) || c == '-' || c == '_' || c == '.';
    }

    private static boolean isKeyFileSetting(List<String> tokens) {
        int n = tokens.size();
        return n >= 2 && tokens.get(n - 1).equals("file") && (tokens.get(n - 2).equals("keys") || tokens.get(n - 2).equals("key"));
    }

    /** False when the file carries a dev marker or a known dev key, or cannot be read (fails closed). */
    private static boolean keyFileIsClean(String location) {
        try {
            String path = location.startsWith("file:") ? location.substring("file:".length()) : location;
            String text = Files.readString(Path.of(path), StandardCharsets.UTF_8);
            String lower = text.toLowerCase(Locale.ROOT);
            if (DEV_MARKERS.stream().anyMatch(lower::contains)) {
                return false;
            }
            for (String line : text.split("\\R")) {
                int eq = line.indexOf('=');
                if (eq > 0 && !line.startsWith("#") && KNOWN_DEV_KEY_FINGERPRINTS.contains(sha256(line.substring(eq + 1).trim()))) {
                    return false;
                }
            }
            return true;
        } catch (IOException | RuntimeException unreadable) {
            return false;
        }
    }

    private static String sha256(String value) {
        try {
            return HexFormat.of().formatHex(MessageDigest.getInstance("SHA-256").digest(value.getBytes(StandardCharsets.UTF_8)));
        } catch (NoSuchAlgorithmException e) {
            throw new IllegalStateException(e);
        }
    }

    private static String valueOf(Environment env, String name) {
        try {
            return env.getProperty(name);
        } catch (IllegalArgumentException unresolved) {
            return null;
        }
    }

    /** Splits a name such as {@code payments.billReference-key} or {@code IAM_STEP_UP_BINDING_KEY} into lower-case words. */
    static List<String> tokens(String name) {
        return Arrays.stream(name.replaceAll("([a-z0-9])([A-Z])", "$1 $2").split("[^A-Za-z0-9]+"))
                .filter(t -> !t.isEmpty()).map(t -> t.toLowerCase(Locale.ROOT)).toList();
    }
}
