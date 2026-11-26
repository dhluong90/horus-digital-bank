package com.horus.bap.commons.session;

import jakarta.servlet.FilterChain;
import jakarta.servlet.ServletException;
import jakarta.servlet.http.Cookie;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.servlet.http.HttpServletRequestWrapper;
import jakarta.servlet.http.HttpServletResponse;
import java.io.IOException;
import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.util.Collections;
import java.util.Enumeration;
import java.util.List;
import java.util.Optional;
import org.springframework.http.HttpHeaders;
import org.springframework.web.filter.OncePerRequestFilter;

/**
 * Turns the session cookie into the bearer token stored behind it, so the resource server validates it like any other token:
 * signature, expiry, issuer. A request that already has an Authorization header is left alone. A cookie that points to nothing
 * adds no header, and the request then fails as unauthenticated.
 */
public class SessionTokenFilter extends OncePerRequestFilter {

    public static final String SESSION_ID_ATTRIBUTE = SessionTokenFilter.class.getName() + ".id";

    private final SessionStore sessions;
    private final String cookieName;
    private final SessionRefresher refresher;
    private final Duration refreshMargin;
    private final Clock clock;

    /** A reader of sessions: a token that has expired is not passed on, and the request fails as unauthenticated. */
    public SessionTokenFilter(SessionStore sessions, SessionProperties props) {
        this(sessions, props, null, Duration.ZERO, Clock.systemUTC());
    }

    /** The owner of sessions: a token that expires within {@code refreshMargin} is renewed before the request goes on. */
    public SessionTokenFilter(SessionStore sessions, SessionProperties props, SessionRefresher refresher, Duration refreshMargin,
                              Clock clock) {
        this.sessions = sessions;
        this.cookieName = props.cookieName();
        this.refresher = refresher;
        this.refreshMargin = refreshMargin;
        this.clock = clock;
    }

    @Override
    protected void doFilterInternal(HttpServletRequest request, HttpServletResponse response, FilterChain chain)
            throws ServletException, IOException {
        if (request.getHeader(HttpHeaders.AUTHORIZATION) != null) {
            chain.doFilter(request, response);
            return;
        }
        Optional<String> id = cookie(request);
        Optional<Session> session = id.flatMap(sessions::find).flatMap(s -> usable(id.get(), s));
        if (session.isEmpty()) {
            chain.doFilter(request, response);
            return;
        }
        request.setAttribute(SESSION_ID_ATTRIBUTE, id.get());
        chain.doFilter(new BearerRequest(request, "Bearer " + session.get().accessToken()), response);
    }

    /** Renews a token near expiry when there is a refresher; a token that has really expired is never passed on. */
    private Optional<Session> usable(String id, Session session) {
        Instant now = clock.instant();
        if (refresher != null && session.accessTokenExpiresWithin(refreshMargin, now)) {
            Optional<Session> renewed = refresher.refresh(id, session);
            if (renewed.isEmpty()) {
                sessions.delete(id);
            }
            return renewed;
        }
        if (session.accessTokenExpiresWithin(Duration.ZERO, now)) {
            return Optional.empty();
        }
        return Optional.of(session);
    }

    private Optional<String> cookie(HttpServletRequest request) {
        Cookie[] cookies = request.getCookies();
        if (cookies == null) {
            return Optional.empty();
        }
        for (Cookie c : cookies) {
            if (cookieName.equals(c.getName())) {
                return Optional.ofNullable(c.getValue());
            }
        }
        return Optional.empty();
    }

    private static final class BearerRequest extends HttpServletRequestWrapper {
        private final String authorization;

        BearerRequest(HttpServletRequest request, String authorization) {
            super(request);
            this.authorization = authorization;
        }

        @Override
        public String getHeader(String name) {
            return HttpHeaders.AUTHORIZATION.equalsIgnoreCase(name) ? authorization : super.getHeader(name);
        }

        @Override
        public Enumeration<String> getHeaders(String name) {
            return HttpHeaders.AUTHORIZATION.equalsIgnoreCase(name) ? Collections.enumeration(List.of(authorization))
                    : super.getHeaders(name);
        }

        @Override
        public Enumeration<String> getHeaderNames() {
            List<String> names = Collections.list(super.getHeaderNames());
            if (names.stream().noneMatch(HttpHeaders.AUTHORIZATION::equalsIgnoreCase)) {
                names.add(HttpHeaders.AUTHORIZATION);
            }
            return Collections.enumeration(names);
        }
    }
}
