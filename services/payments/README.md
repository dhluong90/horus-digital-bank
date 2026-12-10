# payments

Payment order lifecycle with its audit trail and outbox events on `payments.events.v1`. The contract is Payment Order v2 (`/api/v2/payment-orders`, ADR-0009): one request for every payment method, the payment type is a code from the bank profile, and the states are those of ADR-0008. The v1 order operations and `/api/v1/fast-participants` are deprecated (sunset 2027-03-31). The v2 orders go to the bank's payment hub through `payment-hub-acl` (submitted once, with `Idempotency-Key` = paymentId and `validUntil`; a lost status is recovered by a status query, never by a second submission) and, under hold pattern B, take a channel hold through `core-acl`. Hub events arrive on `payment-hub-acl.events.v1` and are applied once, by status rank. Port 8082. Own database schema `payments`. It records and orders; the decisions are taken in `payment-process`.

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
| `PAYMENT_HUB_ACL_URL`, `CORE_ACL_URL` | localhost:8092, localhost:8091 | the two anti-corruption layers |
| `SERVICE_TOKEN_URI`, `PAYMENTS_SVC_CLIENT_ID`, `PAYMENTS_SVC_CLIENT_SECRET` | empty, `payments-svc`, empty | client-credentials sign-in for the ACL calls; the client holds `svc:payment-hub-acl.read/write` and `svc:core-acl.read/write` |
| `HUB_EVENTS_CONSUMER_ENABLED`, `HUB_EVENTS_TOPIC`, `HUB_EVENTS_GROUP_ID` | false, `payment-hub-acl.events.v1`, `payments` | the inbox for hub status events |
| `PAYMENTS_HOLD_PATTERN` | A | `holds.pattern` of the bank profile: A, the hub checks funds; B, a channel hold through core-acl at authorise |
| `PAYMENTS_HOLD_RELEASE_LEASE` | PT1M | pattern B: how long one replica owns a hold it claimed for release before another replica may claim it |
| `PAYMENTS_VALID_UNTIL_INSTANT`, `PAYMENTS_CLOCK_SKEW_GRACE` | PT15M, PT60S | `validUntil` of an instant submission and the grace before a "not found" is final |

A v2 order's daily limit reservation is pinned when the order is handed to the hub, so the 30-minute reservation TTL
never gives back the amount of a payment in flight. It becomes `CONSUMED` when the order settles (and stays consumed on a
return) and is released when the order fails, is rejected or expires, in the same transaction as the order's state change.

Account facts for payment validation (`GET /api/v1/accounts/{accountId}/facts`: owner, product, currency, status, restrictions; no balance) are read from the bank's core through `core-acl` on every call, in the caller's tenant; nothing is stored. An account the core does not know is `404 ACCOUNT_NOT_FOUND`; a core that does not answer is `503 CORE_UNAVAILABLE` (D-080, #355).

The service is called with the service-client token of `payment-process` (scopes `svc:payments.read` and `svc:payments.write`, audience `payments`, client `payment-process-svc`; env `OIDC_AUDIENCE`, `OIDC_ALLOWED_CLIENTS`). See `api/openapi.yaml`. Storing an already resolved proxy lookup (record mode of `POST /api/v1/proxy-lookups`) also needs `svc:payments.proxy-record`, which no client holds by default; grant it only to a tool that seeds lookups, never to a channel-facing client.
