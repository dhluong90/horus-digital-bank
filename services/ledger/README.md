# ledger

Accounts, balances, holds and double-entry journals. Posts to the bank core through the core port and answers balance reads for the channels. Port 8083. Own database schema `ledger` (Flyway, `db/migration`).

## Run locally

`make demo` from the repository root starts the whole stack. Alone: `mvn -pl services/ledger spring-boot:run` with PostgreSQL, Kafka and Keycloak reachable.

## Environment

| Variable | Default | Meaning |
|---|---|---|
| `PORT` | 8083 | HTTP port |
| `DB_URL`, `DB_USER`, `DB_PASSWORD` | local ledger database, demo password | PostgreSQL connection; set the password from the environment |
| `CORE_URL` | http://localhost:9090 | the bank core (the mock in the demo) |
| `KAFKA_BOOTSTRAP` | localhost:9092 | Kafka for the outbox relay |
| `OIDC_ISSUER`, `OIDC_JWKS_URI` | empty | Keycloak realm `horus-bank`; tokens are validated on every call |
| `OIDC_AUDIENCE`, `OIDC_ALLOWED_CLIENTS` | `ledger`, `customer-bff-svc,payment-process-svc` | only service tokens for the ledger audience from these clients; scopes `svc:ledger.read` and `svc:ledger.write`; the customer comes from `X-Customer-Id` and only for a token with `svc:on-behalf` |
| `HORUS_SECURITY_ENABLED` | true | turn off only in tests |
| `SPRING_FLYWAY_LOCATIONS` | `classpath:db/migration` | add `classpath:db/seed` to load the demo seed (Satish Kumar, C-1001: Everyday 0001 S$5,000, Savings 0002 S$10,000); the compose file does this |

## Sample

```bash
curl -s -H "Authorization: Bearer $TOKEN" localhost:8083/api/v1/accounts   # the caller's accounts and balances
```
