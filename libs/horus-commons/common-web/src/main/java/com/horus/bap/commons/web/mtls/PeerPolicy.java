package com.horus.bap.commons.web.mtls;

import java.net.InetAddress;
import java.net.UnknownHostException;
import java.security.cert.CertificateParsingException;
import java.security.cert.X509Certificate;
import java.util.Collection;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Set;
import javax.naming.InvalidNameException;
import javax.naming.ldap.LdapName;
import javax.naming.ldap.Rdn;
import javax.security.auth.x500.X500Principal;

/** The two decisions of the mTLS filter, kept free of the servlet API so they can be tested with plain certificates. */
final class PeerPolicy {

    private PeerPolicy() {
    }

    /**
     * The names that identify the peer: its DNS subject alternative names, or, only when it has none, the common name(s) of its
     * subject. The subject is parsed as an RFC 2253 distinguished name, so an escaped comma inside a value ({@code CN=evil\,CN=x})
     * stays part of that value and cannot add a second CN.
     */
    static Set<String> names(X509Certificate cert) {
        Set<String> names = new LinkedHashSet<>();
        try {
            Collection<List<?>> sans = cert.getSubjectAlternativeNames();
            if (sans != null) {
                for (List<?> san : sans) {
                    if (san.size() >= 2 && Integer.valueOf(2).equals(san.get(0)) && san.get(1) instanceof String dns) {
                        names.add(dns);
                    }
                }
            }
        } catch (CertificateParsingException e) {
            // a certificate whose extensions cannot be read has no names, so the caller is refused
            return Set.of();
        }
        if (!names.isEmpty()) {
            return names;
        }
        try {
            LdapName dn = new LdapName(cert.getSubjectX500Principal().getName(X500Principal.RFC2253));
            for (Rdn rdn : dn.getRdns()) {
                if ("CN".equalsIgnoreCase(rdn.getType()) && rdn.getValue() instanceof String cn) {
                    names.add(cn);
                }
            }
        } catch (InvalidNameException e) {
            // a subject that cannot be parsed gives no name, so the caller is refused
            return Set.of();
        }
        return names;
    }

    /** True when one name of the peer is in the list. An empty list refuses everyone. */
    static boolean callerAllowed(X509Certificate peer, List<String> allowed) {
        if (peer == null || allowed.isEmpty()) {
            return false;
        }
        Set<String> names = names(peer);
        return allowed.stream().anyMatch(names::contains);
    }

    /**
     * True for loopback (the container's own health check) and for an address inside one of the CIDRs. An empty list allows
     * loopback only: it fails closed.
     */
    static boolean sourceAllowed(String remoteAddress, List<String> cidrs) {
        try {
            InetAddress addr = InetAddress.getByName(remoteAddress);
            if (addr.isLoopbackAddress()) {
                return true;
            }
            for (String cidr : cidrs) {
                if (inside(addr.getAddress(), cidr)) {
                    return true;
                }
            }
            return false;
        } catch (UnknownHostException | RuntimeException e) {
            return false;
        }
    }

    private static boolean inside(byte[] addr, String cidr) throws UnknownHostException {
        String[] parts = cidr.split("/");
        byte[] net = InetAddress.getByName(parts[0].strip()).getAddress();
        if (net.length != addr.length) {
            return false;
        }
        int bits = parts.length > 1 ? Integer.parseInt(parts[1].strip()) : net.length * 8;
        for (int i = 0; i < bits; i++) {
            int mask = 0x80 >> (i % 8);
            if ((addr[i / 8] & mask) != (net[i / 8] & mask)) {
                return false;
            }
        }
        return true;
    }
}
