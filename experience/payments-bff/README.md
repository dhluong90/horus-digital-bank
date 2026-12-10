# payments-bff

Backend for the payments journey. Port 8085. No database. Maps the channel form (`OWN_TRANSFER`) to the `payment-process` command with this service's own client-credentials token (`payments-bff-svc`) and `Idempotency-Key`, naming the customer in `X-Customer-Id` and `X-Tenant-Id`; the customer's token is never forwarded, and pushes finished payments to the app.

- `POST /v1/payments` answers 202, also on an idempotent replay (with `Idempotency-Replayed: true`).
- `GET /v1/payments/{id}` polls; `Retry-After` while PENDING.
- `GET /v1/payments/stream` is server-sent events (`payment.status`), fed by the topic `payments.events.v1`. Each instance reads with its own consumer group from the latest offset and sends only the caller's finished payments.
- `POST /v1/payments/step-ups` and `POST /v1/payments/step-ups/{challengeId}/verify` back the "Confirm it's you" sheet. They forward to iam with the same service token; iam's codes pass through and an iam outage answers 503 `SERVICE_UNAVAILABLE`. For `PAYMENT_ORDER_SIGN` the app sends only `paymentId`; the BFF reads the stored order and binds its accounts, currency and amount, and passes the amount and masked payee to iam for dynamic linking (unknown order: 404 `PAYMENT_NOT_FOUND`). The BFF cannot consume a step-up: it holds `svc:iam.write`, not `svc:iam.step-up.consume`. The server decides when step-up is needed; the app only shows it.
- The session cookie is read from Redis (`sess:*`, written by customer-bff) and turned into the stored access token; the tenant comes from the token.

## Environment

| Variable | Default | Meaning |
|---|---|---|
| `PORT` | 8085 | HTTP port |
| `PAYMENT_PROCESS_URL` | http://localhost:8081 | payment-process |
| `IAM_URL` | http://localhost:8087 | iam, for customer step-up; `payments-bff-svc` needs `svc:iam.write` |
| `payments-bff.iam.order-sign-action` | `PAYMENT_ORDER_SIGN` | step-up action whose binding is derived from the stored order |
| `payments-bff.iam.payee-keys` | `payeeRef,proxyValue` | binding keys shown masked as the payee for other actions |
| `REDIS_HOST`, `REDIS_PORT` | localhost, 6379 | session store (read only) |
| `KAFKA_BOOTSTRAP` | localhost:9092 | order events |
| `OIDC_ISSUER`, `OIDC_JWKS_URI` | local Keycloak | token validation |
| `OIDC_AUDIENCE`, `OIDC_ALLOWED_CLIENTS` | `payments-bff`, `customer-pwa,customer-bff` | customer tokens only; a service token is refused |
| `SERVICE_TOKEN_URI`, `SERVICES_CLIENT_ID`, `SERVICES_CLIENT_SECRET` | empty, `payments-bff-svc`, empty | client-credentials sign-in for the calls to payment-process and iam |
| `SESSION_COOKIE_NAME` | hb_session | cookie name |
