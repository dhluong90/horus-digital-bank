package com.horus.bap.payments;

import com.nimbusds.jose.JOSEObjectType;
import com.nimbusds.jose.JWSAlgorithm;
import com.nimbusds.jose.JWSHeader;
import com.nimbusds.jose.crypto.RSASSASigner;
import com.nimbusds.jose.jwk.JWKSet;
import com.nimbusds.jose.jwk.RSAKey;
import com.nimbusds.jwt.JWTClaimsSet;
import com.nimbusds.jwt.SignedJWT;
import com.sun.net.httpserver.HttpServer;
import java.io.IOException;
import java.net.InetSocketAddress;
import java.nio.charset.StandardCharsets;
import java.security.KeyPair;
import java.security.KeyPairGenerator;
import java.security.interfaces.RSAPrivateKey;
import java.security.interfaces.RSAPublicKey;
import java.time.Instant;
import java.util.Date;
import java.util.List;
import java.util.function.UnaryOperator;

/**
 * A stand-in for the identity provider in the negative token tests (#131): it serves a JWKS on a local port, so the service checks
 * tokens with its real decoder, and it mints tokens the way the demo realm issues them. {@link #down} makes the key set unreachable.
 */
final class IssuerStub {

    static final String ISSUER = "http://localhost:8180/realms/horus-bank";
    static final String KID = "test-signing-key";

    private final KeyPair keys = rsa();
    private final KeyPair otherKeys = rsa();
    private final HttpServer server;
    volatile boolean down;

    IssuerStub() {
        try {
            server = HttpServer.create(new InetSocketAddress("127.0.0.1", 0), 0);
        } catch (IOException e) {
            throw new IllegalStateException(e);
        }
        String jwks = new JWKSet(new RSAKey.Builder((RSAPublicKey) keys.getPublic()).keyID(KID).build()).toString();
        server.createContext("/certs", exchange -> {
            byte[] body = down ? "{\"error\":\"unavailable\"}".getBytes(StandardCharsets.UTF_8) : jwks.getBytes(StandardCharsets.UTF_8);
            exchange.getResponseHeaders().add("Content-Type", "application/json");
            exchange.sendResponseHeaders(down ? 503 : 200, body.length);
            exchange.getResponseBody().write(body);
            exchange.close();
        });
        server.start();
    }

    String jwksUri() {
        return "http://127.0.0.1:" + server.getAddress().getPort() + "/certs";
    }

    /** The claims of a good service token for this service; each test changes one thing. */
    static JWTClaimsSet.Builder claims(String audience, String azp, String tenant, String scope) {
        Instant now = Instant.now();
        return new JWTClaimsSet.Builder().issuer(ISSUER).subject("service-account-" + azp).audience(audience).claim("azp", azp)
                .claim("scope", scope).claim("tenant_id", tenant).issueTime(Date.from(now)).expirationTime(Date.from(now.plusSeconds(300)));
    }

    String sign(JWTClaimsSet claims) {
        return sign(claims, keys, KID);
    }

    /** Signed by a key the identity provider never published, under the published key id: a forged signature. */
    String forge(JWTClaimsSet claims) {
        return sign(claims, otherKeys, KID);
    }

    /** Signed by a key the key set does not hold, under an id it does not know: the decoder has to fetch the key set again. */
    String signWithUnknownKey(JWTClaimsSet claims) {
        return sign(claims, otherKeys, "rotated-" + System.nanoTime());
    }

    static String bearer(String token) {
        return "Bearer " + token;
    }

    static JWTClaimsSet with(JWTClaimsSet.Builder base, UnaryOperator<JWTClaimsSet.Builder> change) {
        return change.apply(base).build();
    }

    private static String sign(JWTClaimsSet claims, KeyPair pair, String kid) {
        try {
            SignedJWT jwt = new SignedJWT(new JWSHeader.Builder(JWSAlgorithm.RS256).type(JOSEObjectType.JWT).keyID(kid).build(), claims);
            jwt.sign(new RSASSASigner((RSAPrivateKey) pair.getPrivate()));
            return jwt.serialize();
        } catch (com.nimbusds.jose.JOSEException e) {
            throw new IllegalStateException(e);
        }
    }

    private static KeyPair rsa() {
        try {
            KeyPairGenerator g = KeyPairGenerator.getInstance("RSA");
            g.initialize(2048);
            return g.generateKeyPair();
        } catch (java.security.GeneralSecurityException e) {
            throw new IllegalStateException(e);
        }
    }

    static List<String> leakWords() {
        return List.of("Exception", "exception", "at com.", "at org.", "Jwt", "JWT", "JWK", "jwk", "signature", "Signature", "audience",
                "expired", "issuer", "azp", "client", "kid", "Nimbus", "nimbus", "Caused by", "127.0.0.1", "certs");
    }
}
