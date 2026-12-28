# customer-bff

Backend for the customer app: sign-in, accounts and home. Port 8084. No database. Serves the PWA bundle in the demo image.

Accounts (D-098): the account list comes from the customer's account relationships in `customer` (`GET /api/v1/parties/{partyId}/account-relationships`), and the balances from `payments` (`POST /api/v1/accounts/balances:query`, at most 50 ids per call), which reads them from the bank's core and keeps only the accounts the core says the customer owns. Nothing is cached. A down core is `503 CORE_UNAVAILABLE`, never a stale balance. The account name comes from the core product code (`customer-bff.accounts.product-names`) and the masked number from the core id (`masked-digits`, `check-digit-suffix`). The ledger service is not called.

Sign-in: `POST /v1/sessions` exchanges username and password for tokens at Keycloak (confidential client `customer-bff`, password grant, POC only), keeps them in Redis under `sess:<id>`, and sets the HttpOnly, SameSite=Lax cookie `hb_session`. A filter turns the cookie into the stored access token before the normal token check. The edge passes the cookie through. Known POC limit: the access token lasts 15 minutes and is not refreshed.

## Environment

| Variable | Default | Meaning |
|---|---|---|
| `PORT` | 8084 | HTTP port |
| `REDIS_HOST`, `REDIS_PORT` | localhost, 6379 | session store |
| `CUSTOMER_URL` | http://localhost:8086 | the customer's account list (relationships) |
| `PAYMENTS_URL` | http://localhost:8082 | balances, read from the core by payments |
| `KEYCLOAK_TOKEN_URI` | realm `horus-bank` token endpoint | sign-in |
| `KEYCLOAK_CLIENT_ID`, `KEYCLOAK_CLIENT_SECRET` | `customer-bff`, required | confidential client; no default for the secret |
| `OIDC_ISSUER`, `OIDC_JWKS_URI` | local Keycloak | token validation |
| `OIDC_AUDIENCE`, `OIDC_ALLOWED_CLIENTS` | `customer-bff`, `customer-pwa,customer-bff` | customer tokens only; a service token is refused |
| `HORUS_SERVICE_TOKEN_CONNECT_TIMEOUT`, `HORUS_SERVICE_TOKEN_READ_TIMEOUT` | PT1S, PT3S | how long to wait for the token endpoint. After a failure the service does not ask again for 2 seconds; a token that is still valid stays in use |
| `SERVICE_TOKEN_URI`, `SERVICES_CLIENT_ID`, `SERVICES_CLIENT_SECRET` | empty, `customer-bff-svc`, empty | client-credentials sign-in for the calls to `customer` and `payments`, which name the customer in `X-Customer-Id`; the client holds `svc:customer.read`, `svc:payments.balances.read` and `svc:on-behalf` |
| `SESSION_REFRESH_MARGIN` | 2m | the access token is renewed with the refresh token when it expires within this long |
| `SESSION_COOKIE_NAME`, `SESSION_COOKIE_SECURE` | hb_session, false | cookie name; set `SESSION_COOKIE_SECURE=true` behind https |

## Sample

```bash
curl -s -c jar -H 'Content-Type: application/json' -d '{"username":"satish","password":"Satish-demo-1"}' localhost:8080/v1/sessions
curl -s -b jar localhost:8080/v1/accounts
```
