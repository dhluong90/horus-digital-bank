# payments-bff

Backend for the payments journey. Port 8085. No database. Maps the channel form (`OWN_TRANSFER`) to the `payment-process` command and `Idempotency-Key`, and pushes finished payments to the app. `POST /v1/payments` exchanges the customer's access token (RFC 8693, ADR-0011) for a token of at most 60 seconds for `payment-process` and calls it with that token only; the customer's own token is never forwarded. The other calls (reads, step-up) still use this service's client-credentials token (`payments-bff-svc`) with the customer in `X-Customer-Id` and `X-Tenant-Id` until #456.

- `POST /v1/payments` answers 202, also on an idempotent replay (with `Idempotency-Replayed: true`).
- `GET /v1/payments/{id}` polls; `Retry-After` while PENDING or PENDING_AUTH. `status: PENDING_AUTH` means the payment waits for "Confirm it's you"; the app reacts to it and sends the token (#439).
- `GET /v1/payments/stream` is server-sent events (`payment.status`), fed by the topic `payments.events.v1`. Each instance reads with its own consumer group from the latest offset and sends only the caller's finished payments.
- `POST /v1/payments` also takes `type: SG_FAST_ACCOUNT` with `creditorAccount` (number, bank code, typed name) to pay an account at another bank (payment-process contract of #291).
- `POST /v1/payments` also takes `type: PAYNOW_PROXY` with the `lookupId` of a confirmed name check, and `type: SGQR` with `lookupId` and the scanned `qrPayload` (#437). Both go to payment-process as `SG_P2P`; payments checks the lookup and the amount and reference the QR fixes, and a refusal ends the payment `REJECTED` with `QR_AMOUNT_MISMATCH`, `QR_REFERENCE_MISMATCH` or `QR_EXPIRED` in fixed wording. The `qrPayload` is never logged or echoed. A payment read back shows `SGQR` for a scanned QR and `PAYNOW_PROXY` for a proxy (#441). Demo: `tools/demo-pay-proxy-qr.sh` (built-in QR: Kopi Corner, S$12.50).
- `GET /v1/payments/fast-participants`: the FAST bank list (screens 04, 05).
- `POST /v1/payments/proxy-lookups` and `POST /v1/payments/proxy-lookups/{lookupId}:confirm`: the name check (masked name and opaque id only; the party comes from the token; confirm answers 404 for a lookup that is not the caller's). Idempotent on `Idempotency-Key`.
- `GET /v1/payments/own-bank-accounts/{accountId}/holder-name` (#370): the holder's name of a payable Harbour Bank account, for screen 06; one identical `422 ACCOUNT_NAME_UNAVAILABLE` for an unknown, closed or blocked account; counts against the name-check limit; never cached. A slow payment network on the name check answers `504 NAME_CHECK_TIMEOUT`, an unreachable one `503 NAME_CHECK_UNAVAILABLE`, both with "nothing was sent" (#371); the network limit stays `429 RATE_LIMITED` with `Retry-After`.
- `GET /v1/payments/payees` and `GET /v1/payments/payees/{payeeId}`: the caller's saved payees. `newPayee` is true until the first payment to the payee was signed.
- `POST /v1/payments/payees`, `POST /v1/payments/payees/{payeeId}:rename` and `DELETE /v1/payments/payees/{payeeId}` (#294): each needs a verified step-up for `PAYEE_ADD` (`payeeType`, `payeeRef`), `PAYEE_RENAME` (`payeeId`, `name`) or `PAYEE_DELETE` (`payeeId`), sent in the `X-Step-Up-Token` header. The BFF relays the token to `customer` for that one call, which owns the payee and spends it at iam; the token is not stored or logged. A proxy payee is name-checked on the value being saved first (`PROXY_NOT_FOUND` stops the add). Attempts are limited per customer (`payments-bff.step-up-rate-limit`, own window, `429 RATE_LIMITED`). Another customer's payee answers `404 PAYEE_NOT_FOUND`, the same as an unknown id.
- Upstream failures are mapped to a short list of BFF codes with fixed wording (`UpstreamErrors`); any other upstream refusal or outage is `503 SERVICE_UNAVAILABLE`. The hub rate limit is `429 RATE_LIMITED` with `Retry-After`.
- Not built yet (TODO, backend not merged): payment methods `GET /v1/payments/methods` (#191), pay by PayNow and QR (#292, #293), proxy registration list, register and remove (#295, #346), step-up verify (#370, #372).
- `POST /v1/payments/step-ups` and `POST /v1/payments/step-ups/{challengeId}/verify` back the "Confirm it's you" sheet. They forward to iam with the same service token; iam's codes pass through and an iam outage answers 503 `SERVICE_UNAVAILABLE`. For `PAYMENT_ORDER_SIGN` the app sends only `paymentId`; the BFF reads the stored order and binds its accounts, currency and amount, and passes the amount and masked payee to iam for dynamic linking (unknown order: 404 `PAYMENT_NOT_FOUND`). The BFF cannot consume a step-up: it holds `svc:iam.write`, not `svc:iam.step-up.consume`. The server decides when step-up is needed; the app only shows it. For another bank the binding's `creditorRef` is `bankCode:accountNumber`, read from payment-process (`/process/v1/payments/{id}/creditor`) because the case shows the number masked; it is never returned to the app.
- `POST /v1/payments/{paymentId}/step-up` (`payments:write`, `Idempotency-Key`) sends the one-time `stepUpToken` from `verifyStepUp` for a payment waiting in `PENDING_AUTH`: `202` when delivered, `429 STEP_UP_RATE_LIMITED` (5 delivered a minute per customer, `STEP_UP_RATE_MAX`, `STEP_UP_RATE_WINDOW`), `409 PAYMENT_NOT_PENDING`, `422 STEP_UP_INVALID` (not a token), `404 PAYMENT_NOT_FOUND`, `503 STEP_UP_UNAVAILABLE`. The payment process hands the token to payments, which spends it at iam; the BFF never calls iam consume. A token iam refuses leaves the payment waiting until the window ends (5 minutes), then it ends `REJECTED` with `STEP_UP_EXPIRED`; follow the payment with `GET /v1/payments/{id}` or the stream.
- The session cookie is read from Redis (`sess:*`, written by customer-bff) and turned into the stored access token; the tenant comes from the token.

## Environment

| Variable | Default | Meaning |
|---|---|---|
| `PORT` | 8085 | HTTP port |
| `PAYMENT_PROCESS_URL` | http://localhost:8081 | payment-process |
| `PAYMENTS_URL`, `CUSTOMER_URL` | http://localhost:8082, http://localhost:8086 | payments (name checks, bank list) and customer (payees) |
| `IAM_URL` | http://localhost:8087 | iam, for customer step-up; `payments-bff-svc` needs `svc:iam.write` |
| `payments-bff.iam.order-sign-action` | `PAYMENT_ORDER_SIGN` | step-up action whose binding is derived from the stored order |
| `payments-bff.iam.payee-keys` | `payeeRef,proxyValue` | binding keys shown masked as the payee for other actions |
| `REDIS_HOST`, `REDIS_PORT` | localhost, 6379 | session store (read only) |
| `KAFKA_BOOTSTRAP` | localhost:9092 | order events |
| `OIDC_ISSUER`, `OIDC_JWKS_URI` | local Keycloak | token validation |
| `OIDC_AUDIENCE`, `OIDC_ALLOWED_CLIENTS` | `payments-bff`, `customer-pwa,customer-bff` | customer tokens only; a service token is refused |
| `SERVICE_TOKEN_URI`, `SERVICES_CLIENT_ID`, `SERVICES_CLIENT_SECRET` | empty, `payments-bff-svc`, empty | client-credentials sign-in for the calls to payment-process and iam |
| `SESSION_COOKIE_NAME` | hb_session | cookie name |
| `payments-bff.token-exchange.audience`, `.scope` | `payment-process`, `svc:payment.start tenant` | what the start call asks Keycloak for. `tenant` puts the customer id and tenant in the token |
| `payments-bff.token-exchange.connect-timeout`, `.read-timeout`, `.retry-after-seconds` | 1s, 2s, 2 | no retry and no cache; a refusal is `502`, a slow or unreachable Keycloak is `503` with `Retry-After`. `SERVICES_CLIENT_SECRET` is the client secret of the exchange too (client `payments-bff-svc` needs `standard.token.exchange.enabled`) |
