package com.horus.bap.commons.web.mtls;

import jakarta.servlet.FilterChain;
import jakarta.servlet.ServletException;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.servlet.http.HttpServletResponse;
import java.io.IOException;
import java.security.cert.X509Certificate;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.web.filter.OncePerRequestFilter;

/**
 * On the mTLS port: the client certificate (already checked against the CA in the handshake) must name a service in
 * {@code horus.mtls.allowed-callers}; an empty list refuses every call. On the main port: when {@code plain-allowed-sources} is set,
 * only loopback and those networks may use it, so a peer cannot go round the mTLS port.
 */
class MtlsPeerFilter extends OncePerRequestFilter {

    private static final Logger LOG = LoggerFactory.getLogger(MtlsPeerFilter.class);
    private final MtlsProperties props;

    MtlsPeerFilter(MtlsProperties props) {
        this.props = props;
    }

    @Override
    protected void doFilterInternal(HttpServletRequest request, HttpServletResponse response, FilterChain chain)
            throws ServletException, IOException {
        if (request.getLocalPort() == props.port()) {
            X509Certificate[] chainOfPeer = (X509Certificate[]) request.getAttribute("jakarta.servlet.request.X509Certificate");
            X509Certificate peer = chainOfPeer == null || chainOfPeer.length == 0 ? null : chainOfPeer[0];
            if (!PeerPolicy.callerAllowed(peer, props.allowedCallers())) {
                LOG.warn("mTLS peer refused: names={} not in the allowed callers", peer == null ? "none" : PeerPolicy.names(peer));
                refuse(response, "PEER_NOT_ALLOWED", "This service certificate may not call here.");
                return;
            }
        } else if (!props.plainAllowedSources().isEmpty() && !PeerPolicy.sourceAllowed(request.getRemoteAddr(), props.plainAllowedSources())) {
            LOG.warn("plain port refused for source {}", request.getRemoteAddr());
            refuse(response, "PLAIN_PORT_RESTRICTED", "Service calls use the mTLS port.");
            return;
        }
        chain.doFilter(request, response);
    }

    private static void refuse(HttpServletResponse response, String code, String detail) throws IOException {
        response.setStatus(HttpServletResponse.SC_FORBIDDEN);
        response.setContentType("application/problem+json");
        response.getWriter().write("{\"type\":\"https://errors.horus.bank/forbidden\",\"title\":\"Forbidden\",\"status\":403,\"code\":\""
                + code + "\",\"detail\":\"" + detail + "\"}");
    }
}
