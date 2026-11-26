package com.horus.bap.commons.session;

import java.security.SecureRandom;
import java.util.Base64;
import java.util.Optional;
import org.springframework.data.redis.core.StringRedisTemplate;
import tools.jackson.databind.ObjectMapper;

/** Sessions in Redis under {@code <prefix><id>}. A read renews the idle timeout. */
public class SessionStore {

    private static final SecureRandom RANDOM = new SecureRandom();

    private final StringRedisTemplate redis;
    private final ObjectMapper json;
    private final SessionProperties props;

    public SessionStore(StringRedisTemplate redis, ObjectMapper json, SessionProperties props) {
        this.redis = redis;
        this.json = json;
        this.props = props;
    }

    /** An unguessable id: 256 random bits. */
    public static String newId() {
        byte[] bytes = new byte[32];
        RANDOM.nextBytes(bytes);
        return Base64.getUrlEncoder().withoutPadding().encodeToString(bytes);
    }

    public void save(String id, Session session) {
        redis.opsForValue().set(key(id), json.writeValueAsString(session), props.idleTimeout());
    }

    public Optional<Session> find(String id) {
        if (id == null || id.isBlank() || id.length() > 64) {
            return Optional.empty();
        }
        String raw = redis.opsForValue().getAndExpire(key(id), props.idleTimeout());
        return raw == null ? Optional.empty() : Optional.of(json.readValue(raw, Session.class));
    }

    public void delete(String id) {
        if (id != null && !id.isBlank() && id.length() <= 64) {
            redis.delete(key(id));
        }
    }

    private String key(String id) {
        return props.keyPrefix() + id;
    }
}
