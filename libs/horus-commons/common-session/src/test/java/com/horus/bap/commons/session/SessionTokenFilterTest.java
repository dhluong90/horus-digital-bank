package com.horus.bap.commons.session;

import static org.assertj.core.api.Assertions.assertThat;

import jakarta.servlet.http.Cookie;
import jakarta.servlet.http.HttpServletRequest;
import java.time.Duration;
import java.util.Optional;
import java.util.concurrent.atomic.AtomicReference;
import org.junit.jupiter.api.Test;
import org.springframework.mock.web.MockFilterChain;
import org.springframework.mock.web.MockHttpServletRequest;
import org.springframework.mock.web.MockHttpServletResponse;

/** The cookie becomes the stored bearer token; nothing else does. */
class SessionTokenFilterTest {

    private static final SessionProperties PROPS = new SessionProperties("hb_session", "sess:", Duration.ofMinutes(30), false);

    private final SessionStore store = new SessionStore(null, null, PROPS) {
        @Override
        public Optional<Session> find(String id) {
            return "known".equals(id) ? Optional.of(new Session("bank-a", "C-1001", "Alice Tan", "tok-alice", "r", null)) : Optional.empty();
        }
    };
    private final SessionTokenFilter filter = new SessionTokenFilter(store, PROPS);

    private String authorizationSeenDownstream(MockHttpServletRequest request) throws Exception {
        AtomicReference<String> seen = new AtomicReference<>();
        filter.doFilter(request, new MockHttpServletResponse(), (rq, rs) -> seen.set(((HttpServletRequest) rq).getHeader("Authorization")));
        return seen.get();
    }

    @Test
    void aKnownSessionCookieBecomesTheBearerToken() throws Exception {
        MockHttpServletRequest request = new MockHttpServletRequest("GET", "/v1/home");
        request.setCookies(new Cookie("hb_session", "known"));
        assertThat(authorizationSeenDownstream(request)).isEqualTo("Bearer tok-alice");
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
}
