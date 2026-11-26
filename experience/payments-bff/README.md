# payments-bff

Backend for the payments journey. Port 8085. No database. Maps the channel form (`OWN_TRANSFER`) to the `payment-process` command with the caller's own token and `Idempotency-Key`, and pushes finished payments to the app.

- `POST /v1/payments` answers 202, also on an idempotent replay (with `Idempotency-Replayed: true`).
- `GET /v1/payments/{id}` polls; `Retry-After` while PENDING.
- `GET /v1/payments/stream` is server-sent events (`payment.status`), fed by the topic `payments.events.v1`. Each instance reads with its own consumer group from the latest offset and sends only the caller's finished payments.
- The session cookie is read from Redis (`sess:*`, written by customer-bff) and turned into the stored access token; the tenant comes from the token.

## Environment

| Variable | Default | Meaning |
|---|---|---|
| `PORT` | 8085 | HTTP port |
| `PAYMENT_PROCESS_URL` | http://localhost:8081 | payment-process |
| `REDIS_HOST`, `REDIS_PORT` | localhost, 6379 | session store (read only) |
| `KAFKA_BOOTSTRAP` | localhost:9092 | order events |
| `OIDC_ISSUER`, `OIDC_JWKS_URI` | local Keycloak | token validation |
| `SESSION_COOKIE_NAME` | hb_session | cookie name |
