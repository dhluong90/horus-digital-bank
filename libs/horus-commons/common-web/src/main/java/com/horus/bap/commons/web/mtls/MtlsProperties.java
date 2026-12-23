package com.horus.bap.commons.web.mtls;

import org.springframework.boot.context.properties.ConfigurationProperties;

/**
 * Mutual TLS listener for service to service calls (#129). When enabled, the service opens one more HTTPS port that requires a
 * client certificate signed by the CA in the trust store. The main port is untouched, so probes and the operator API keep working.
 * Callers present their own certificate through the JVM default key store (javax.net.ssl.keyStore), which the JDK HTTP client uses.
 *
 * @param enabled        off by default; the compose demo and the charts turn it on
 * @param port           the HTTPS port
 * @param keyStore       PKCS12 file holding this service's key and certificate
 * @param keyStorePassword password of the key store (from a secret, never from the repository)
 * @param trustStore     PKCS12 file holding the CA that signs every service certificate
 * @param trustStorePassword password of the trust store
 */
@ConfigurationProperties("horus.mtls")
public record MtlsProperties(boolean enabled, int port, String keyStore, String keyStorePassword, String trustStore,
                             String trustStorePassword) {
}
