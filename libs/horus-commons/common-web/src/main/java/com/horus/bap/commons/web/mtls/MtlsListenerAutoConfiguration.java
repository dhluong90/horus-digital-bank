package com.horus.bap.commons.web.mtls;

import java.io.FileInputStream;
import java.io.IOException;
import java.security.GeneralSecurityException;
import java.security.KeyStore;
import java.util.ArrayList;
import java.util.List;
import javax.net.ssl.KeyManagerFactory;
import javax.net.ssl.SSLContext;
import javax.net.ssl.TrustManager;
import javax.net.ssl.TrustManagerFactory;
import javax.net.ssl.X509TrustManager;
import org.apache.catalina.connector.Connector;
import org.apache.coyote.http11.Http11NioProtocol;
import org.apache.tomcat.util.net.SSLHostConfig;
import org.apache.tomcat.util.net.SSLHostConfigCertificate;
import org.springframework.beans.factory.config.BeanFactoryPostProcessor;
import org.springframework.boot.autoconfigure.AutoConfiguration;
import org.springframework.boot.autoconfigure.condition.ConditionalOnClass;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.boot.autoconfigure.condition.ConditionalOnWebApplication;
import org.springframework.boot.context.properties.EnableConfigurationProperties;
import org.springframework.boot.context.properties.bind.Binder;
import org.springframework.boot.tomcat.servlet.TomcatServletWebServerFactory;
import org.springframework.boot.web.server.WebServerFactoryCustomizer;
import org.springframework.boot.web.servlet.FilterRegistrationBean;
import org.springframework.context.annotation.Bean;
import org.springframework.core.Ordered;
import org.springframework.core.env.Environment;

/**
 * Service to service mutual TLS when horus.mtls.enabled is true (#129): the client identity for every outgoing call, and the
 * listener with the peer filter when a port is set. A missing store, password or file stops the start: it fails closed.
 */
@AutoConfiguration
@ConditionalOnWebApplication(type = ConditionalOnWebApplication.Type.SERVLET)
@ConditionalOnProperty(prefix = "horus.mtls", name = "enabled", havingValue = "true")
@EnableConfigurationProperties(MtlsProperties.class)
public class MtlsListenerAutoConfiguration {

    /**
     * Sets the JVM default SSL context before any HTTP client is built. The JDK HTTP client of every adapter then presents this
     * service's certificate and trusts the dev or bank CA next to the JVM's own CAs. The password is read from the mounted file; it
     * is never in a system property or an environment variable, which the JVM and the container runtime echo.
     */
    @Bean
    static BeanFactoryPostProcessor horusMtlsClientContext(Environment env) {
        return beanFactory -> {
            MtlsProperties p = Binder.get(env).bind("horus.mtls", MtlsProperties.class).get();
            try {
                SSLContext.setDefault(clientContext(p));
            } catch (GeneralSecurityException | IOException e) {
                throw new IllegalStateException("horus.mtls: cannot build the client SSL context: " + e.getMessage(), e);
            }
        };
    }

    static SSLContext clientContext(MtlsProperties p) throws GeneralSecurityException, IOException {
        require(p.keyStore(), "horus.mtls.key-store");
        require(p.trustStore(), "horus.mtls.trust-store");
        KeyStore keys = load(p.keyStore(), p.keyPassword());
        KeyManagerFactory kmf = KeyManagerFactory.getInstance(KeyManagerFactory.getDefaultAlgorithm());
        kmf.init(keys, p.keyPassword());
        // The JVM's own CAs (cacerts) plus the service CA.
        TrustManagerFactory jvm = TrustManagerFactory.getInstance(TrustManagerFactory.getDefaultAlgorithm());
        jvm.init((KeyStore) null);
        TrustManagerFactory own = TrustManagerFactory.getInstance(TrustManagerFactory.getDefaultAlgorithm());
        own.init(load(p.trustStore(), p.trustPassword()));
        SSLContext ctx = SSLContext.getInstance("TLS");
        ctx.init(kmf.getKeyManagers(), new TrustManager[] {merged(jvm, own)}, null);
        return ctx;
    }

    private static KeyStore load(String file, char[] password) throws GeneralSecurityException, IOException {
        KeyStore ks = KeyStore.getInstance("PKCS12");
        try (FileInputStream in = new FileInputStream(file)) {
            ks.load(in, password);
        }
        return ks;
    }

    private static X509TrustManager merged(TrustManagerFactory... factories) {
        List<X509TrustManager> managers = new ArrayList<>();
        for (TrustManagerFactory f : factories) {
            for (TrustManager tm : f.getTrustManagers()) {
                if (tm instanceof X509TrustManager x) {
                    managers.add(x);
                }
            }
        }
        return new X509TrustManager() {
            @Override
            public void checkClientTrusted(java.security.cert.X509Certificate[] chain, String authType) throws java.security.cert.CertificateException {
                check(chain, authType, true);
            }

            @Override
            public void checkServerTrusted(java.security.cert.X509Certificate[] chain, String authType) throws java.security.cert.CertificateException {
                check(chain, authType, false);
            }

            private void check(java.security.cert.X509Certificate[] chain, String authType, boolean client) throws java.security.cert.CertificateException {
                java.security.cert.CertificateException last = null;
                for (X509TrustManager m : managers) {
                    try {
                        if (client) {
                            m.checkClientTrusted(chain, authType);
                        } else {
                            m.checkServerTrusted(chain, authType);
                        }
                        return;
                    } catch (java.security.cert.CertificateException e) {
                        last = e;
                    }
                }
                throw last == null ? new java.security.cert.CertificateException("no trust manager") : last;
            }

            @Override
            public java.security.cert.X509Certificate[] getAcceptedIssuers() {
                return managers.stream().flatMap(m -> java.util.Arrays.stream(m.getAcceptedIssuers())).toArray(java.security.cert.X509Certificate[]::new);
            }
        };
    }

    @Bean
    @ConditionalOnClass(TomcatServletWebServerFactory.class)
    @ConditionalOnProperty(prefix = "horus.mtls", name = "port")
    WebServerFactoryCustomizer<TomcatServletWebServerFactory> horusMtlsConnector(MtlsProperties p) {
        require(p.keyStore(), "horus.mtls.key-store");
        require(p.trustStore(), "horus.mtls.trust-store");
        char[] keyPassword = p.keyPassword();
        char[] trustPassword = p.trustPassword();
        return factory -> factory.addAdditionalConnectors(connector(p, new String(keyPassword), new String(trustPassword)));
    }

    @Bean
    @ConditionalOnProperty(prefix = "horus.mtls", name = "port")
    FilterRegistrationBean<MtlsPeerFilter> horusMtlsPeerFilter(MtlsProperties p) {
        FilterRegistrationBean<MtlsPeerFilter> bean = new FilterRegistrationBean<>(new MtlsPeerFilter(p));
        bean.setOrder(Ordered.HIGHEST_PRECEDENCE + 1);
        return bean;
    }

    static Connector connector(MtlsProperties p, String keyPassword, String trustPassword) {
        Connector connector = new Connector(Http11NioProtocol.class.getName());
        connector.setScheme("https");
        connector.setSecure(true);
        connector.setPort(p.port());
        connector.setProperty("SSLEnabled", "true");
        SSLHostConfig ssl = new SSLHostConfig();
        ssl.setProtocols("TLSv1.3+TLSv1.2");
        // A client without a certificate signed by the trusted CA is refused in the handshake.
        ssl.setCertificateVerification("required");
        ssl.setTruststoreFile(p.trustStore());
        ssl.setTruststorePassword(trustPassword);
        ssl.setTruststoreType("PKCS12");
        SSLHostConfigCertificate cert = new SSLHostConfigCertificate(ssl, SSLHostConfigCertificate.Type.UNDEFINED);
        cert.setCertificateKeystoreFile(p.keyStore());
        cert.setCertificateKeystorePassword(keyPassword);
        cert.setCertificateKeystoreType("PKCS12");
        ssl.addCertificate(cert);
        connector.addSslHostConfig(ssl);
        return connector;
    }

    private static void require(String value, String name) {
        if (value == null || value.isBlank()) {
            throw new IllegalStateException(name + " is required when horus.mtls.enabled is true. The service fails closed.");
        }
    }
}
