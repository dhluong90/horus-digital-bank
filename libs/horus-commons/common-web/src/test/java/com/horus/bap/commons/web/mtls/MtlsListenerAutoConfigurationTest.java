package com.horus.bap.commons.web.mtls;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.io.InputStream;
import java.security.cert.CertificateFactory;
import java.security.cert.X509Certificate;
import java.util.List;
import org.apache.catalina.connector.Connector;
import org.apache.tomcat.util.net.SSLHostConfig;
import org.junit.jupiter.api.Test;

class MtlsListenerAutoConfigurationTest {

    private static X509Certificate cert(String name) throws Exception {
        try (InputStream in = MtlsListenerAutoConfigurationTest.class.getResourceAsStream("/mtls/" + name + ".crt")) {
            return (X509Certificate) CertificateFactory.getInstance("X.509").generateCertificate(in);
        }
    }

    private static MtlsProperties props(List<String> callers) {
        return new MtlsProperties(true, 9443, "/tls/keystore.p12", "/tls/truststore.p12", null, "pw", "pw", callers, List.of());
    }

    @Test
    void connectorRequiresAClientCertificateSignedByTheTrustedCa() {
        Connector c = MtlsListenerAutoConfiguration.connector(props(List.of("payments-bff")), "pw", "pw");
        assertEquals(9443, c.getPort());
        assertTrue(c.getSecure());
        SSLHostConfig ssl = c.findSslHostConfigs()[0];
        assertEquals(SSLHostConfig.CertificateVerification.REQUIRED, ssl.getCertificateVerification());
        assertEquals("/tls/truststore.p12", ssl.getTruststoreFile());
    }

    @Test
    void aPeerOnTheListIsAllowed() throws Exception {
        assertTrue(PeerPolicy.callerAllowed(cert("payments-bff"), List.of("payments-bff", "payment-process")));
    }

    @Test
    void aValidPeerThatIsNotOnTheListIsRefused() throws Exception {
        assertFalse(PeerPolicy.callerAllowed(cert("customer-bff"), List.of("payments-bff")));
    }

    @Test
    void anEmptyListRefusesEveryCall() throws Exception {
        assertFalse(PeerPolicy.callerAllowed(cert("payments-bff"), List.of()));
        assertFalse(new MtlsProperties(true, 9443, "k", "t", null, "pw", "pw", null, null).allowedCallers().size() > 0);
    }

    @Test
    void noCertificateIsRefused() {
        assertFalse(PeerPolicy.callerAllowed(null, List.of("payments-bff")));
    }

    @Test
    void plainPortAllowsLoopbackAndTheListedNetworksOnly() {
        List<String> cidrs = List.of("10.250.77.0/24");
        assertTrue(PeerPolicy.sourceAllowed("127.0.0.1", cidrs));
        assertTrue(PeerPolicy.sourceAllowed("10.250.77.1", cidrs));
        assertFalse(PeerPolicy.sourceAllowed("172.20.0.9", cidrs));
        assertFalse(PeerPolicy.sourceAllowed("not-an-address-.invalid", cidrs));
    }

    @Test
    void aMissingStoreStopsTheStart() {
        MtlsProperties noStore = new MtlsProperties(true, 9443, null, "/t", null, "pw", "pw", List.of(), List.of());
        assertThrows(IllegalStateException.class, () -> MtlsListenerAutoConfiguration.clientContext(noStore));
    }

    @Test
    void aMissingPasswordStopsTheStart() {
        MtlsProperties noPassword = new MtlsProperties(true, 9443, "/k", "/t", null, null, null, List.of(), List.of());
        assertThrows(IllegalStateException.class, noPassword::keyPassword);
    }
}
