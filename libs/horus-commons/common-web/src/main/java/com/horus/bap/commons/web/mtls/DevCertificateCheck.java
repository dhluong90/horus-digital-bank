package com.horus.bap.commons.web.mtls;

import java.io.IOException;
import java.io.InputStream;
import java.nio.file.Files;
import java.nio.file.Path;
import java.security.GeneralSecurityException;
import java.security.KeyStore;
import java.security.cert.Certificate;
import java.security.cert.X509Certificate;
import java.util.ArrayList;
import java.util.Collections;
import java.util.List;
import java.util.Locale;
import org.springframework.boot.context.properties.bind.Binder;
import org.springframework.core.env.Environment;

/**
 * Finds the dev certificates of {@code tools/gen-dev-mtls-certs.sh} in the mTLS stores (#575).
 *
 * <p>The generator puts {@code OU=DEV-ONLY} in every subject it writes. Certificates made before that carry the CA name
 * {@code HORUS dev mTLS CA}. A store is refused when any certificate in it (a key entry's chain or a trusted CA) has either
 * marker in its subject or issuer, or when the store cannot be opened: the check fails closed. It only reads the stores; it
 * never sets the SSL context, so it can run before {@link MtlsListenerAutoConfiguration} and leaves the listener to it.
 */
public final class DevCertificateCheck {

    /** Lower-case parts of a subject or issuer name that mark a dev certificate. */
    static final List<String> DEV_SUBJECT_MARKERS = List.of("ou=dev-only", "dev-only mtls ca", "horus dev mtls ca");

    private DevCertificateCheck() {
    }

    /**
     * Returns the settings ({@code horus.mtls.key-store}, {@code horus.mtls.trust-store}) whose store holds a dev certificate
     * or cannot be read. Empty when mTLS is off. Never returns a path, a password or a subject.
     */
    public static List<String> offenders(Environment env) {
        MtlsProperties p;
        try {
            p = Binder.get(env).bind("horus.mtls", MtlsProperties.class).orElse(null);
        } catch (RuntimeException unbindable) {
            return List.of("horus.mtls");
        }
        if (p == null || !p.enabled()) {
            return List.of();
        }
        List<String> offenders = new ArrayList<>();
        if (!clean(p.keyStore(), p::keyPassword)) {
            offenders.add("horus.mtls.key-store");
        }
        if (!clean(p.trustStore(), p::trustPassword)) {
            offenders.add("horus.mtls.trust-store");
        }
        return offenders;
    }

    /** True when the subject or issuer of the certificate carries a dev marker. */
    static boolean isDev(X509Certificate cert) {
        return hasMarker(cert.getSubjectX500Principal().getName()) || hasMarker(cert.getIssuerX500Principal().getName());
    }

    private static boolean hasMarker(String rfc2253) {
        String lower = rfc2253.toLowerCase(Locale.ROOT);
        return DEV_SUBJECT_MARKERS.stream().anyMatch(lower::contains);
    }

    private static boolean clean(String file, java.util.function.Supplier<char[]> password) {
        if (file == null || file.isBlank()) {
            // A missing store is refused by the listener at start; nothing here to inspect.
            return true;
        }
        try (InputStream in = Files.newInputStream(Path.of(file))) {
            KeyStore ks = KeyStore.getInstance("PKCS12");
            ks.load(in, password.get());
            for (String alias : Collections.list(ks.aliases())) {
                List<Certificate> certs = new ArrayList<>();
                Certificate[] chain = ks.getCertificateChain(alias);
                if (chain != null) {
                    certs.addAll(List.of(chain));
                }
                Certificate single = ks.getCertificate(alias);
                if (single != null) {
                    certs.add(single);
                }
                for (Certificate c : certs) {
                    if (c instanceof X509Certificate x && isDev(x)) {
                        return false;
                    }
                }
            }
            return true;
        } catch (IOException | GeneralSecurityException | RuntimeException unreadable) {
            return false;
        }
    }
}
