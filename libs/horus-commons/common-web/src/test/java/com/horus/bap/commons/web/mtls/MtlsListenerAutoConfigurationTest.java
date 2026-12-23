package com.horus.bap.commons.web.mtls;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import org.apache.catalina.connector.Connector;
import org.apache.tomcat.util.net.SSLHostConfig;
import org.junit.jupiter.api.Test;

class MtlsListenerAutoConfigurationTest {

    private final MtlsListenerAutoConfiguration config = new MtlsListenerAutoConfiguration();

    @Test
    void connectorRequiresAClientCertificateSignedByTheTrustedCa() {
        Connector c = MtlsListenerAutoConfiguration.connector(new MtlsProperties(true, 9443, "/tls/keystore.p12", "pw", "/tls/truststore.p12", "pw"));
        assertEquals(9443, c.getPort());
        assertTrue(c.getSecure());
        SSLHostConfig ssl = c.findSslHostConfigs()[0];
        assertEquals(SSLHostConfig.CertificateVerification.REQUIRED, ssl.getCertificateVerification());
        assertEquals("/tls/truststore.p12", ssl.getTruststoreFile());
    }

    @Test
    void aMissingStoreOrPasswordStopsTheStart() {
        assertThrows(IllegalStateException.class, () -> config.horusMtlsConnector(new MtlsProperties(true, 9443, null, "pw", "/t", "pw")));
        assertThrows(IllegalStateException.class, () -> config.horusMtlsConnector(new MtlsProperties(true, 9443, "/k", "pw", "/t", " ")));
    }
}
