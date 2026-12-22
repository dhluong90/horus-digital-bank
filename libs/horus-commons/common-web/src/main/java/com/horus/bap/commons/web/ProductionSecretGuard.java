package com.horus.bap.commons.web;

import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;
import java.util.Locale;
import java.util.Set;
import java.util.TreeSet;
import org.springframework.core.env.ConfigurableEnvironment;
import org.springframework.core.env.EnumerablePropertySource;
import org.springframework.core.env.Environment;
import org.springframework.core.env.PropertySource;

/**
 * Refuses to start in a production profile while a secret still holds a demo default (#132). A setting counts as a secret
 * when its name contains password, secret or key; it holds a demo default when its value contains a demo marker. The
 * message names the setting, never the value. Other profiles (dev, simulator, demo and the compose stack) are not checked.
 *
 * <p>Settings: {@code horus.security.production-profiles} (default {@code prod,production}) and
 * {@code horus.security.demo-secret-markers} (default {@code demo,not-a-secret,changeme}).
 */
public final class ProductionSecretGuard {

    static final String PROFILES_PROPERTY = "horus.security.production-profiles";
    static final String MARKERS_PROPERTY = "horus.security.demo-secret-markers";
    private static final List<String> SECRET_WORDS = List.of("password", "secret", "key");

    private ProductionSecretGuard() {
    }

    public static void check(Environment env) {
        List<String> production = list(env.getProperty(PROFILES_PROPERTY, "prod,production"));
        if (Arrays.stream(env.getActiveProfiles()).noneMatch(production::contains)) {
            return;
        }
        List<String> markers = list(env.getProperty(MARKERS_PROPERTY, "demo,not-a-secret,changeme"));
        Set<String> offenders = new TreeSet<>();
        if (env instanceof ConfigurableEnvironment configurable) {
            for (PropertySource<?> source : configurable.getPropertySources()) {
                if (source instanceof EnumerablePropertySource<?> enumerable) {
                    for (String name : enumerable.getPropertyNames()) {
                        if (isSecretName(name) && holdsDemoValue(env, name, markers)) {
                            offenders.add(name);
                        }
                    }
                }
            }
        }
        if (!offenders.isEmpty()) {
            throw new IllegalStateException("Production profile refuses demo default secrets. Set a real value from the secret store for: "
                    + String.join(", ", offenders) + ".");
        }
    }

    private static boolean isSecretName(String name) {
        String lower = name.toLowerCase(Locale.ROOT);
        return SECRET_WORDS.stream().anyMatch(lower::contains);
    }

    private static boolean holdsDemoValue(Environment env, String name, List<String> markers) {
        String value;
        try {
            value = env.getProperty(name);
        } catch (IllegalArgumentException unresolved) {
            return false;
        }
        if (value == null) {
            return false;
        }
        String lower = value.toLowerCase(Locale.ROOT);
        return markers.stream().anyMatch(lower::contains);
    }

    private static List<String> list(String csv) {
        List<String> out = new ArrayList<>();
        for (String part : csv.split(",")) {
            if (!part.isBlank()) {
                out.add(part.trim().toLowerCase(Locale.ROOT));
            }
        }
        return out;
    }
}
