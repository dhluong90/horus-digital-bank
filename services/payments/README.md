# payments

Payment order lifecycle with its audit trail and outbox events on `payments.events.v1`. The contract is Payment Order v2 (`/api/v2/payment-orders`, ADR-0009): one request for every payment method, the payment type is a code from the bank profile, and the states are those of ADR-0008. The v1 order operations and `/api/v1/fast-participants` are deprecated (sunset 2027-03-31); the v1 code path is what runs until the v2 implementation lands. Port 8082. Own database schema `payments`. It records and orders; the decisions are taken in `payment-process`.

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
