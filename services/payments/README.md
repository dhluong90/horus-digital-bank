# payments

Payment order lifecycle (created, completed, rejected) with its audit trail and outbox events on `payments.events.v1`. Port 8082. Own database schema `payments`. It records and orders; the decisions are taken in `payment-process`.

## Run locally

`make demo` from the repository root. Alone: `mvn -pl services/payments spring-boot:run` with PostgreSQL, Kafka and Keycloak reachable.

## Environment

| Variable | Default | Meaning |
|---|---|---|
| `PORT` | 8082 | HTTP port |
| `DB_URL`, `DB_USER`, `DB_PASSWORD` | local payments database | PostgreSQL connection |
| `KAFKA_BOOTSTRAP` | localhost:9092 | Kafka for the outbox relay; the relay creates the topic |
| `OIDC_ISSUER`, `OIDC_JWKS_URI` | empty | Keycloak realm `horus-bank` |
| `PAYMENTS_BUSINESS_ZONE` | Asia/Singapore | the day boundary for daily totals |
| `EVENTS_RELAY_ENABLED` | true | turn off only in tests |

The service is called with the service-client token of `payment-process` (scopes `svc:payments.read` and `svc:payments.write`, audience `payments`, client `payment-process-svc`; env `OIDC_AUDIENCE`, `OIDC_ALLOWED_CLIENTS`). See `api/openapi.yaml`.
