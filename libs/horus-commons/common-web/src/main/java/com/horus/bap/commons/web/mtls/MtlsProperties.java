package com.horus.bap.commons.web.mtls;

import java.util.List;
import org.springframework.boot.context.properties.ConfigurationProperties;

/**
 * Mutual TLS between services (#129). Off by default; the compose demo and the charts turn it on.
 *
 * <p>When enabled, this service presents its own certificate on every outgoing HTTPS call (default SSL context: its key store, and
 * the JVM's own CAs plus the CA in the trust store, so an HTTPS Keycloak or bank endpoint keeps working). When {@code port} is set,
 * it also opens that HTTPS port, which requires a client certificate signed by the trusted CA and whose name is in
 * {@code allowedCallers}. The main port is untouched, so probes and the operator API keep working.
 *
 * @param enabled            turns on the client identity and, with {@code port}, the listener
 * @param port               the HTTPS port of the listener; 0 or unset means no listener (a caller only)
 * @param keyStore           PKCS12 file holding this service's key and certificate
 * @param trustStore         PKCS12 file holding the CA that signs every service certificate
 * @param passwordFile       file holding the password of both stores (a mounted secret; read at start, never logged)
 * @param keyStorePassword   password given directly; for tests only, use {@code passwordFile}
 * @param trustStorePassword same, for the trust store
 * @param allowedCallers     service names (certificate SAN or CN) that may call the listener; empty or missing refuses every call
 * @param plainAllowedSources CIDRs that may use the main (plain) port besides this host's loopback, when the listener is on; empty
 *                           or missing means loopback only (fail closed). Kubernetes sets the node and operator networks here so
 *                           kubelet probes keep working, and the network policy restricts the port as well.
 */
@ConfigurationProperties("horus.mtls")
public record MtlsProperties(boolean enabled, int port, String keyStore, String trustStore, String passwordFile, String keyStorePassword,
                             String trustStorePassword, List<String> allowedCallers, List<String> plainAllowedSources) {

    public MtlsProperties {
        allowedCallers = allowedCallers == null ? List.of() : List.copyOf(allowedCallers);
        plainAllowedSources = plainAllowedSources == null ? List.of() : List.copyOf(plainAllowedSources);
    }

    public boolean listener() {
        return enabled && port > 0;
    }

    char[] keyPassword() {
        return password(keyStorePassword);
    }

    char[] trustPassword() {
        return password(trustStorePassword);
    }

    private char[] password(String direct) {
        if (direct != null && !direct.isBlank()) {
            return direct.toCharArray();
        }
        if (passwordFile == null || passwordFile.isBlank()) {
            throw new IllegalStateException("horus.mtls needs horus.mtls.password-file (or a password). The service fails closed.");
        }
        try {
            return java.nio.file.Files.readString(java.nio.file.Path.of(passwordFile)).strip().toCharArray();
        } catch (java.io.IOException e) {
            throw new IllegalStateException("horus.mtls.password-file cannot be read: " + passwordFile, e);
        }
    }
}
