package com.horus.bap.commons.web.mtls;

import org.apache.catalina.connector.Connector;
import org.apache.coyote.http11.Http11NioProtocol;
import org.apache.tomcat.util.net.SSLHostConfig;
import org.apache.tomcat.util.net.SSLHostConfigCertificate;
import org.springframework.boot.autoconfigure.AutoConfiguration;
import org.springframework.boot.autoconfigure.condition.ConditionalOnClass;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.boot.autoconfigure.condition.ConditionalOnWebApplication;
import org.springframework.boot.context.properties.EnableConfigurationProperties;
import org.springframework.boot.tomcat.servlet.TomcatServletWebServerFactory;
import org.springframework.boot.web.server.WebServerFactoryCustomizer;
import org.springframework.context.annotation.Bean;

/** Adds the mTLS connector to Tomcat when horus.mtls.enabled is true. A missing store or password stops the start: it fails closed. */
@AutoConfiguration
@ConditionalOnWebApplication(type = ConditionalOnWebApplication.Type.SERVLET)
@ConditionalOnClass(TomcatServletWebServerFactory.class)
@ConditionalOnProperty(prefix = "horus.mtls", name = "enabled", havingValue = "true")
@EnableConfigurationProperties(MtlsProperties.class)
public class MtlsListenerAutoConfiguration {

    @Bean
    WebServerFactoryCustomizer<TomcatServletWebServerFactory> horusMtlsConnector(MtlsProperties p) {
        require(p.keyStore(), "horus.mtls.key-store");
        require(p.keyStorePassword(), "horus.mtls.key-store-password");
        require(p.trustStore(), "horus.mtls.trust-store");
        require(p.trustStorePassword(), "horus.mtls.trust-store-password");
        return factory -> factory.addAdditionalConnectors(connector(p));
    }

    static Connector connector(MtlsProperties p) {
        Connector connector = new Connector(Http11NioProtocol.class.getName());
        connector.setScheme("https");
        connector.setSecure(true);
        connector.setPort(p.port() > 0 ? p.port() : 8443);
        connector.setProperty("SSLEnabled", "true");
        SSLHostConfig ssl = new SSLHostConfig();
        ssl.setProtocols("TLSv1.3+TLSv1.2");
        // A client without a certificate signed by the trusted CA is refused in the handshake.
        ssl.setCertificateVerification("required");
        ssl.setTruststoreFile(p.trustStore());
        ssl.setTruststorePassword(p.trustStorePassword());
        ssl.setTruststoreType("PKCS12");
        SSLHostConfigCertificate cert = new SSLHostConfigCertificate(ssl, SSLHostConfigCertificate.Type.UNDEFINED);
        cert.setCertificateKeystoreFile(p.keyStore());
        cert.setCertificateKeystorePassword(p.keyStorePassword());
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
