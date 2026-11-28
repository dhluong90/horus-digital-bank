package com.horus.bap.commons.session;

import static org.assertj.core.api.Assertions.assertThat;

import jakarta.servlet.http.Cookie;
import jakarta.servlet.http.HttpServletRequest;
import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.time.ZoneOffset;
import java.util.Optional;
import java.util.concurrent.atomic.AtomicReference;
import org.junit.jupiter.api.Test;
import org.springframework.mock.web.MockFilterChain;
import org.springframework.mock.web.MockHttpServletRequest;
import org.springframework.mock.web.MockHttpServletResponse;

/** The cookie becomes the stored bearer token; nothing else does. */
class SessionTokenFilterTest {

    private static final SessionProperties PROPS = new SessionProperties("hb_session", "sess:", Duration.ofMinutes(30), Duration.ofMinutes(2), false);

    private static final Instant NOW = Instant.parse("2026-11-27T09:00:00Z");
    private static final Clock CLOCK = Clock.fixed(NOW, ZoneOffset.UTC);

    private final SessionStore store = new SessionStore(null, null, PROPS) {
        @Override
        public Optional<Session> find(String id) {
            return "known".equals(id) ? Optional.of(new Session("bank-a", "C-1001", "Satish Kumar", "tok-satish", "r", NOW.plusSeconds(600))) : Optional.empty();
        }
    };
    private final SessionTokenFilter filter = new SessionTokenFilter(store, PROPS, null, Duration.ZERO, CLOCK);

    private String authorizationSeenDownstream(MockHttpServletRequest request) throws Exception {
        return authorizationSeenDownstream(filter, request);
    }

    private static String authorizationSeenDownstream(SessionTokenFilter filter, MockHttpServletRequest request) throws Exception {
        AtomicReference<String> seen = new AtomicReference<>();
        filter.doFilter(request, new MockHttpServletResponse(), (rq, rs) -> seen.set(((HttpServletRequest) rq).getHeader("Authorization")));
        return seen.get();
    }

    @Test
    void aKnownSessionCookieBecomesTheBearerToken() throws Exception {
        MockHttpServletRequest request = new MockHttpServletRequest("GET", "/v1/home");
        request.setCookies(new Cookie("hb_session", "known"));
        assertThat(authorizationSeenDownstream(request)).isEqualTo("Bearer tok-satish");
    }

    @Test
    void anUnknownSessionCookieAddsNoToken() throws Exception {
        MockHttpServletRequest request = new MockHttpServletRequest("GET", "/v1/home");
        request.setCookies(new Cookie("hb_session", "forged"));
        assertThat(authorizationSeenDownstream(request)).isNull();
    }

    @Test
    void anExplicitAuthorizationHeaderIsLeftAlone() throws Exception {
        MockHttpServletRequest request = new MockHttpServletRequest("GET", "/v1/home");
        request.addHeader("Authorization", "Bearer other");
        request.setCookies(new Cookie("hb_session", "known"));
        assertThat(authorizationSeenDownstream(request)).isEqualTo("Bearer other");
    }

    @Test
    void sessionIdsAreLongAndDifferent() {
        assertThat(SessionStore.newId()).hasSize(43).isNotEqualTo(SessionStore.newId());
    }

    private SessionStore storeHolding(Session session, java.util.List<String> deleted) {
        return new SessionStore(null, null, PROPS) {
            @Override
            public Optional<Session> find(String id) {
                return Optional.of(session);
            }

            @Override
            public void delete(String id) {
                deleted.add(id);
            }
        };
    }

    private MockHttpServletRequest withCookie() {
        MockHttpServletRequest request = new MockHttpServletRequest("GET", "/v1/home");
        request.setCookies(new Cookie("hb_session", "sid"));
        return request;
    }

    @Test
    void aTokenNearExpiryIsRenewedWithTheRefreshTokenAndTheNewOneIsUsed() throws Exception {
        Session old = new Session("bank-a", "C-1001", "Satish Kumar", "tok-old", "refresh-1", NOW.plusSeconds(60));
        var deleted = new java.util.ArrayList<String>();
        SessionRefresher refresher = (id, s) -> Optional.of(s.withTokens("tok-new", "refresh-2", NOW.plusSeconds(900)));
        var f = new SessionTokenFilter(storeHolding(old, deleted), PROPS, refresher, Duration.ofMinutes(2), CLOCK);
        assertThat(authorizationSeenDownstream(f, withCookie())).isEqualTo("Bearer tok-new");
        assertThat(deleted).isEmpty();
    }

    @Test
    void aTokenFarFromExpiryIsNotRefreshed() throws Exception {
        Session fresh = new Session("bank-a", "C-1001", "Satish Kumar", "tok-fresh", "refresh-1", NOW.plusSeconds(800));
        SessionRefresher refresher = (id, s) -> {
            throw new AssertionError("must not refresh");
        };
        var f = new SessionTokenFilter(storeHolding(fresh, new java.util.ArrayList<>()), PROPS, refresher, Duration.ofMinutes(2), CLOCK);
        assertThat(authorizationSeenDownstream(f, withCookie())).isEqualTo("Bearer tok-fresh");
    }

    @Test
    void whenTheRefreshIsRefusedTheSessionIsDeletedAndTheRequestIsUnauthenticated() throws Exception {
        Session old = new Session("bank-a", "C-1001", "Satish Kumar", "tok-old", "refresh-1", NOW.minusSeconds(5));
        var deleted = new java.util.ArrayList<String>();
        var f = new SessionTokenFilter(storeHolding(old, deleted), PROPS, (id, s) -> Optional.empty(), Duration.ofMinutes(2), CLOCK);
        assertThat(authorizationSeenDownstream(f, withCookie())).isNull();
        assertThat(deleted).containsExactly("sid");
    }

    @Test
    void aReaderWithoutRefresherDoesNotPassOnAnExpiredToken() throws Exception {
        Session old = new Session("bank-a", "C-1001", "Satish Kumar", "tok-old", "refresh-1", NOW.minusSeconds(5));
        assertThat(authorizationSeenDownstream(new SessionTokenFilter(storeHolding(old, new java.util.ArrayList<>()), PROPS, null,
                Duration.ZERO, CLOCK), withCookie())).isNull();
    }
}
