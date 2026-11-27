# customer-bff

Backend for the customer app: sign-in, accounts and home. Port 8084. No database. Serves the PWA bundle in the demo image.

Sign-in: `POST /v1/sessions` exchanges username and password for tokens at Keycloak (confidential client `customer-bff`, password grant, POC only), keeps them in Redis under `sess:<id>`, and sets the HttpOnly, SameSite=Lax cookie `hb_session`. A filter turns the cookie into the stored access token before the normal token check. The edge passes the cookie through. Known POC limit: the access token lasts 15 minutes and is not refreshed.

## Environment

| Variable | Default | Meaning |
|---|---|---|
| `PORT` | 8084 | HTTP port |
| `REDIS_HOST`, `REDIS_PORT` | localhost, 6379 | session store |
| `LEDGER_URL` | http://localhost:8083 | balances |
| `KEYCLOAK_TOKEN_URI` | realm `horus-bank` token endpoint | sign-in |
| `KEYCLOAK_CLIENT_ID`, `KEYCLOAK_CLIENT_SECRET` | `customer-bff`, required | confidential client; no default for the secret |
| `OIDC_ISSUER`, `OIDC_JWKS_URI` | local Keycloak | token validation |
| `SESSION_REFRESH_MARGIN` | 2m | the access token is renewed with the refresh token when it expires within this long |
| `SESSION_COOKIE_NAME`, `SESSION_COOKIE_SECURE` | hb_session, false | cookie name; set `SESSION_COOKIE_SECURE=true` behind https |

## Sample

```bash
curl -s -c jar -H 'Content-Type: application/json' -d '{"username":"satish","password":"Satish-demo-1"}' localhost:8080/v1/sessions
curl -s -b jar localhost:8080/v1/accounts
```
