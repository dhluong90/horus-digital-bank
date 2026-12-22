# common-web

Problem responses, correlation id and the OIDC resource server shared by the services.

## Token settings (required)

| Variable | Setting | Rule |
|---|---|---|
| `OIDC_AUDIENCE` | `horus.security.audience` | Required. A blank value stops the start with a message naming the variable. |
| `OIDC_ALLOWED_CLIENTS` | `horus.security.allowed-clients` | Required. A blank or empty list stops the start the same way. |

A refused token gets one generic error text. The reason (audience, client, issuer, expiry, signature) is in the server log only.

## Production guard

When a profile named in `horus.security.production-profiles` (default `prod,production`) is active, the service refuses to start if a setting whose name contains `password`, `secret` or `key` holds a value with a demo marker (`horus.security.demo-secret-markers`, default `demo,not-a-secret,changeme`). The message names the setting, never the value. The `dev`, `simulator` and demo profiles and the compose stack are not checked.
