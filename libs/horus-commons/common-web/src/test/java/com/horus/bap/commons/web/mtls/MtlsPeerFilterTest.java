package com.horus.bap.commons.web.mtls;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.io.InputStream;
import java.security.cert.CertificateFactory;
import java.security.cert.X509Certificate;
import java.util.List;
import java.util.Set;
import org.junit.jupiter.api.Test;
import org.springframework.mock.web.MockFilterChain;
import org.springframework.mock.web.MockHttpServletRequest;
import org.springframework.mock.web.MockHttpServletResponse;

/** Runs the servlet filter itself on both ports: the mTLS listener (9443) and the plain port (8080). */
class MtlsPeerFilterTest {

    private static final int MTLS_PORT = 9443;
    private static final int PLAIN_PORT = 8080;

    private static X509Certificate cert(String name) throws Exception {
        try (InputStream in = MtlsPeerFilterTest.class.getResourceAsStream("/mtls/" + name + ".crt")) {
            return (X509Certificate) CertificateFactory.getInstance("X.509").generateCertificate(in);
        }
    }

    private static MtlsPeerFilter filter(List<String> callers, List<String> plainSources) {
        return new MtlsPeerFilter(new MtlsProperties(true, MTLS_PORT, "/k", "/t", null, "pw", "pw", callers, plainSources));
    }

    private record Outcome(MockHttpServletResponse response, boolean passed) {
    }

    private static Outcome onMtlsPort(MtlsPeerFilter filter, X509Certificate... chain) throws Exception {
        MockHttpServletRequest request = new MockHttpServletRequest("GET", "/v2/payment-orders");
        request.setLocalPort(MTLS_PORT);
        request.setRemoteAddr("10.0.0.7");
        if (chain != null) {
            request.setAttribute("jakarta.servlet.request.X509Certificate", chain);
        }
        return run(filter, request);
    }

    private static Outcome onPlainPort(MtlsPeerFilter filter, String source) throws Exception {
        MockHttpServletRequest request = new MockHttpServletRequest("GET", "/actuator/health/readiness");
        request.setLocalPort(PLAIN_PORT);
        request.setRemoteAddr(source);
        return run(filter, request);
    }

    private static Outcome run(MtlsPeerFilter filter, MockHttpServletRequest request) throws Exception {
        MockHttpServletResponse response = new MockHttpServletResponse();
        MockFilterChain chain = new MockFilterChain();
        filter.doFilter(request, response, chain);
        return new Outcome(response, chain.getRequest() != null);
    }

    private static void assertRefused(Outcome o, String code) throws Exception {
        assertFalse(o.passed(), "the request must not reach the application");
        assertEquals(403, o.response().getStatus());
        assertEquals("application/problem+json", o.response().getContentType());
        assertTrue(o.response().getContentAsString().contains("\"code\":\"" + code + "\""), o.response().getContentAsString());
    }

    @Test
    void noCertificateAttributeIsRefused() throws Exception {
        assertRefused(onMtlsPort(filter(List.of("payments-bff"), List.of()), (X509Certificate[]) null), "PEER_NOT_ALLOWED");
    }

    @Test
    void anEmptyCertificateChainIsRefused() throws Exception {
        assertRefused(onMtlsPort(filter(List.of("payments-bff"), List.of())), "PEER_NOT_ALLOWED");
    }

    @Test
    void aPeerOnTheListPasses() throws Exception {
        Outcome o = onMtlsPort(filter(List.of("payments-bff", "payment-process"), List.of()), cert("payments-bff"));
        assertTrue(o.passed());
        assertEquals(200, o.response().getStatus());
    }

    @Test
    void aCaSignedPeerThatIsNotOnTheListIsRefused() throws Exception {
        X509Certificate peer = cert("ca-signed-customer-bff");
        peer.verify(cert("test-ca").getPublicKey()); // signed by the CA the handshake trusts
        assertRefused(onMtlsPort(filter(List.of("payments-bff"), List.of()), peer, cert("test-ca")), "PEER_NOT_ALLOWED");
    }

    @Test
    void anEmptyAllowedListRefusesEveryPeer() throws Exception {
        assertRefused(onMtlsPort(filter(List.of(), List.of()), cert("payments-bff")), "PEER_NOT_ALLOWED");
        assertRefused(onMtlsPort(filter(null, null), cert("payments-bff")), "PEER_NOT_ALLOWED");
    }

    @Test
    void aSanThatIsNotOnTheListIsRefusedEvenWhenTheCnIs() throws Exception {
        // SAN customer-bff, CN payments-bff: the SAN is the identity, the CN is ignored.
        assertRefused(onMtlsPort(filter(List.of("payments-bff"), List.of()), cert("san-customer-cn-payments")), "PEER_NOT_ALLOWED");
    }

    @Test
    void aCnOnlyCertificateIsJudgedByItsCn() throws Exception {
        assertTrue(onMtlsPort(filter(List.of("payments-bff"), List.of()), cert("cn-only-payments-bff")).passed());
        assertRefused(onMtlsPort(filter(List.of("customer-bff"), List.of()), cert("cn-only-payments-bff")), "PEER_NOT_ALLOWED");
    }

    @Test
    void anEscapedCommaInTheCnCannotSpoofAName() throws Exception {
        X509Certificate spoof = cert("escaped-comma-cn"); // subject CN=evil\,CN=payments-bff,O=HORUS test, no SAN
        assertEquals(Set.of("evil,CN=payments-bff"), PeerPolicy.names(spoof));
        assertFalse(PeerPolicy.callerAllowed(spoof, List.of("payments-bff")));
        assertRefused(onMtlsPort(filter(List.of("payments-bff"), List.of()), spoof), "PEER_NOT_ALLOWED");
    }

    @Test
    void aPlainPortSourceOutsideTheListIsRefused() throws Exception {
        assertRefused(onPlainPort(filter(List.of("payments-bff"), List.of("10.250.77.0/24")), "172.20.0.9"), "PLAIN_PORT_RESTRICTED");
    }

    @Test
    void aPlainPortSourceInsideTheListAndLoopbackPass() throws Exception {
        MtlsPeerFilter f = filter(List.of("payments-bff"), List.of("10.250.77.0/24"));
        assertTrue(onPlainPort(f, "10.250.77.1").passed());
        assertTrue(onPlainPort(f, "127.0.0.1").passed());
        assertTrue(onPlainPort(f, "::1").passed());
    }

    @Test
    void anEmptyPlainSourceListMeansLoopbackOnly() throws Exception {
        for (MtlsPeerFilter f : List.of(filter(List.of("payments-bff"), List.of()), filter(List.of("payments-bff"), null))) {
            assertTrue(onPlainPort(f, "127.0.0.1").passed(), "the container's own health check");
            assertRefused(onPlainPort(f, "10.250.77.1"), "PLAIN_PORT_RESTRICTED");
        }
    }

    @Test
    void theRefusalNamesNoCertificateDetail() throws Exception {
        Outcome o = onMtlsPort(filter(List.of("payments-bff"), List.of()), cert("ca-signed-customer-bff"));
        assertFalse(o.response().getContentAsString().contains("customer-bff"));
    }
}
