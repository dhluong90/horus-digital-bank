package com.horus.bap.customerbff.adapter.in.web;

import com.horus.bap.commons.session.SessionProperties;
import com.horus.bap.commons.web.ProblemException;
import com.horus.bap.customerbff.adapter.in.web.Dtos.Session;
import com.horus.bap.customerbff.adapter.in.web.Dtos.SessionRequest;
import com.horus.bap.customerbff.application.port.in.SessionUseCase;
import com.horus.bap.customerbff.application.port.in.SessionUseCase.SignedIn;
import java.time.Duration;
import org.springframework.http.HttpHeaders;
import org.springframework.http.HttpStatus;
import org.springframework.http.ResponseCookie;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.CookieValue;
import org.springframework.web.bind.annotation.DeleteMapping;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

/** Sign in and sign out. The browser holds only an opaque session id in an HttpOnly cookie; the tokens stay in Redis. */
@RestController
@RequestMapping("/v1/sessions")
class SessionController {

    private final SessionUseCase sessions;
    private final SessionProperties props;

    SessionController(SessionUseCase sessions, SessionProperties props) {
        this.sessions = sessions;
        this.props = props;
    }

    @PostMapping
    ResponseEntity<Session> signIn(@RequestBody SessionRequest body) {
        if (body == null || body.username() == null || body.username().isBlank() || body.password() == null || body.password().isBlank()) {
            throw new ProblemException(400, "MALFORMED_REQUEST", "Malformed request", "username and password are required.");
        }
        SignedIn in = sessions.signIn(body.username().trim(), body.password());
        return ResponseEntity.status(HttpStatus.CREATED).header(HttpHeaders.SET_COOKIE, cookie(in.sessionId(), props.idleTimeout()).toString())
                .body(new Session(in.displayName()));
    }

    @DeleteMapping("/current")
    ResponseEntity<Void> signOut(@CookieValue(name = "${horus.session.cookie-name:hb_session}", required = false) String sessionId) {
        sessions.signOut(sessionId);
        return ResponseEntity.noContent().header(HttpHeaders.SET_COOKIE, cookie("", Duration.ZERO).toString()).build();
    }

    private ResponseCookie cookie(String value, Duration maxAge) {
        return ResponseCookie.from(props.cookieName(), value).httpOnly(true).secure(props.cookieSecure()).sameSite("Lax").path("/")
                .maxAge(maxAge).build();
    }
}
