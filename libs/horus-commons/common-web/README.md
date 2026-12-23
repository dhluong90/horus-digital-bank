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

- **Fails closed.** The guard runs unless a `dev`, `demo` or `simulator` profile is active. There is no `test` profile: one variable must not switch the guard off in a deployment. The build runs tests that name no profile as `simulator` (root `pom.xml`, surefire). No profile, `staging`, `uat`, `live` or any unknown profile is checked. A production-like profile (`prod`, `production`, `live`, `staging`, `uat`, `preprod`) beside a dev profile is checked too. The compose stack sets `demo`, `dev` or `simulator` on each service.
- **No switch.** The profile lists, the known values and the markers are constants in `ProductionSecretGuard`. No setting or environment variable changes them.
- **When it runs.** As soon as the environment is prepared (`ProductionSecretGuardListener`, registered in `META-INF/spring.factories`), before any bean is created, so neither Flyway nor a datasource connects with a demo credential.
- **What it refuses.** Any setting, whatever it is called, whose value is on the list of dev values, holds one as a delimited part (a JDBC URL `password=horus-demo`, a JAAS `password="horus-demo";`, a URI `svc:horus-demo@host`), or carries a marker (`not-a-secret`, `change-me`, `dev-only`). A host name such as `horus-demo-db.bank.internal` is not a match. A setting whose last word is a secret word (`password`, `secret`, `key`, `pepper`, `salt`, `hmac`, `credential`), when empty or shorter than 12 characters. A key file named by a `...keys-file` setting (`PAYMENTS_CREDITOR_KEYS_FILE`, `PROCESS_CREDITOR_KEYS_FILE`), when it carries a dev marker (the dev generator writes `DEV-ONLY`), holds a known dev key, or cannot be read. `horus.security.enabled=false`. With `horus.mtls.enabled=true`, an mTLS key or trust store holding a certificate of `tools/gen-dev-mtls-certs.sh` (`OU=DEV-ONLY` or the older `HORUS dev mTLS CA` in a subject or issuer), or a store that cannot be opened (`DevCertificateCheck`). The guard only reads the stores; the mTLS auto-configuration still builds the SSL context and the listener after it.
- **Empty optional secrets stop a production start.** A secret setting whose default in `application.yml` is empty is refused where the guard runs, even when the feature that uses it is off. Before a production start, give each of these a real value from the secret store: `PAYMENTS_SVC_CLIENT_SECRET`, `PAYMENTS_BILL_REFERENCE_KEY` (payments), `IAM_STEP_UP_BINDING_KEY` (iam), `CUSTOMER_SVC_CLIENT_SECRET`, `CUSTOMER_RESCREEN_HASH_KEY` (customer), `SERVICES_CLIENT_SECRET`, `PROCESS_BILL_REFERENCE_KEY` (payment-process; `SERVICES_CLIENT_SECRET` also in both BFFs), `ACL_SIMULATOR_CORE_LINK_CLIENT_SECRET` (payment-hub-acl). The start stops with a message that names the setting.
- **The message** names the setting, never the value or the file path.
- **Outside the guard.** The guard covers only a service's own copy of a secret. Keycloak itself is not covered: the demo realm file `deploy/keycloak/horus-bank-realm.json` falls back to the demo client secrets and carries demo users, and compose sets the Keycloak admin password. A Keycloak started from that file accepts the demo secrets even when every service holds a real one. A production deployment must not import that realm file and takes the admin password from a secret ([THREAT-MODEL](../../../docs/THREAT-MODEL.md), R-06).
- **edge-gateway has no guard.** It is reactive and does not use common-web, and it holds no secret setting today. Its token rules are a copy of `TokenValidators` (cross-referenced in `platform/edge-gateway/.../security/SecurityConfig.java`; change both together). If the edge gains a secret setting, it needs a copy of the guard too.
- **Adding a dev secret.** Put its value in `ProductionSecretGuard.KNOWN_DEV_SECRETS`. A test reads `deploy/compose.yml` and fails when a compose secret default is missing from the list.

## Identity provider outage

A bad token answers 401. When the key set cannot be fetched, the service answers 503 `IDENTITY_UNAVAILABLE` with `Retry-After`; the caller is not told the token was bad. The reason is logged at error level, with control characters removed.
