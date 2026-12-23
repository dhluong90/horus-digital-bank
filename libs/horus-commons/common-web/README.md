# common-web

Problem responses, correlation id and the OIDC resource server shared by the services.

## Token settings (required)

| Variable | Setting | Rule |
|---|---|---|
| `OIDC_AUDIENCE` | `horus.security.audience` | Required. A blank value stops the start with a message naming the variable. |
| `OIDC_ALLOWED_CLIENTS` | `horus.security.allowed-clients` | Required. A blank or empty list stops the start the same way. |

A refused token gets one generic error text. The reason (audience, client, issuer, expiry, signature) is in the server log only.

## Production guard

A service refuses to start where a secret still holds a known dev value. It is a safety net, not a secret policy: a weak value of 12 characters or more that is not on the list passes.

- **Fails closed.** The guard runs unless a `dev`, `demo`, `simulator` or `test` profile is active. No profile, `staging`, `uat`, `live` or any unknown profile is checked. A production-like profile (`prod`, `production`, `live`, `staging`, `uat`, `preprod`) beside a dev profile is checked too. The compose stack sets `demo`, `dev` or `simulator` on each service.
- **No switch.** The profile lists, the known values and the markers are constants in `ProductionSecretGuard`. No setting or environment variable changes them.
- **What it refuses.** A setting with `password`, `secret`, `key`, `pepper`, `salt`, `token`, `hmac` or `credential` as a word of its name, when its value is on the list of dev values or carries a marker (`not-a-secret`, `change-me`, `dev-only`). A setting whose last word is a secret word, when empty or shorter than 12 characters. A key file named by a `...keys-file` setting (`PAYMENTS_CREDITOR_KEYS_FILE`, `PROCESS_CREDITOR_KEYS_FILE`), when it carries a dev marker (the dev generator writes `DEV-ONLY`), holds a known dev key, or cannot be read. `horus.security.enabled=false`.
- **The message** names the setting, never the value or the file path.
- **Outside the guard.** The Keycloak admin password and the realm's own client definitions are not settings of a service. The services hold the client secrets, and those are on the list.
- **Adding a dev secret.** Put its value in `ProductionSecretGuard.KNOWN_DEV_SECRETS`. A test reads `deploy/compose.yml` and fails when a compose secret default is missing from the list.

## Identity provider outage

A bad token answers 401. When the key set cannot be fetched, the service answers 503 `IDENTITY_UNAVAILABLE` with `Retry-After`; the caller is not told the token was bad. The reason is logged at error level, with control characters removed.
