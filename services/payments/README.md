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
| `PAYMENTS_PROXY_LOOKUP_VALIDITY` | PT15M | how long a proxy or QR lookup stays usable; refused at start-up above PT24H |
| `PAYMENTS_PROXY_LOOKUP_MAX`, `PAYMENTS_PROXY_LOOKUP_WINDOW` | 10, PT1M | lookup budget of one party per tenant; the next lookup in the window answers `429 PROXY_LOOKUP_RATE_LIMITED` with `Retry-After` |
| `PAYMENTS_ON_US_BANK_CODES` | HORUSSGSG | this bank's codes at the hub, comma-separated; a proxy the hub resolves to one of them is on-us |

A v2 order's daily limit reservation is pinned when the order is handed to the hub, so the 30-minute reservation TTL
never gives back the amount of a payment in flight. It becomes `CONSUMED` when the order settles (and stays consumed on a
return) and is released when the order fails, is rejected or expires, in the same transaction as the order's state change.

The service is called with the service-client token of `payment-process` (scopes `svc:payments.read` and `svc:payments.write`, audience `payments`, client `payment-process-svc`; env `OIDC_AUDIENCE`, `OIDC_ALLOWED_CLIENTS`). See `api/openapi.yaml`. Storing an already resolved proxy lookup (record mode of `POST /api/v1/proxy-lookups`) also needs `svc:payments.proxy-record`, which no client holds by default; grant it only to a tool that seeds lookups, never to a channel-facing client. Contract scopes map to Spring authorities by prefix: `payments:read` is `SCOPE_svc:payments.read`, `payments:write` is `SCOPE_svc:payments.write` and `payments:proxy-record` is `SCOPE_svc:payments.proxy-record`. The record-mode scope is also listed on the operation as `x-horus-required-scopes-record-mode`, because the `security` block can only show the scope every call needs.

## Proxy and QR lookup controls

- **Lookup budget.** Every lookup with a `partyId` spends one unit of that party's budget, counted per tenant in PostgreSQL (`pay_proxy_lookup_budget`, one atomic upsert per attempt, committed on its own so a lookup that then fails still counts). A replacement store is a `ProxyLookupBudget` bean.
- **One "not found".** An unknown proxy and a known one that cannot be name-checked both answer `422 PROXY_NOT_FOUND` with the same fixed body.
- **No echo.** Problem `detail` and violations of every lookup error are fixed texts. They never contain the proxy value, the QR payload, a merchant name or a payee name, and `QR_PROXY_TYPE_UNSUPPORTED` never lists the supported proxy types. `QR_PAYLOAD_INVALID` names only `FORMAT`, `CRC` or `LENGTH`, in the violation code.
- **Closed QR decoder** (`SgqrDecoder`). Length bound (1024), CRC-16/CCITT-FALSE of tag 63 before any tag is read, every TLV length inside its value, two levels at most, no I/O.
- **Party binding.** An order may use only a lookup of its own `partyId` (`422 PROXY_LOOKUP_MISMATCH`). A record-mode, unconfirmed or expired lookup never counts where the payment type has `nameCheck: REQUIRED` (`422 NAME_CHECK_REQUIRED`).

## Paying a PayNow proxy

Resolve mode of `POST /api/v1/proxy-lookups` takes `partyId`, a profile `method` and the proxy `value`. The method maps to the proxy type sent to the hub through `payments.proxy-lookup.methods` (default `PAYNOW_MOBILE: MOBILE`, `PAYNOW_NRIC: NRIC`, `PAYNOW_UEN: UEN`); any other method answers `422 PAYMENT_METHOD_UNKNOWN` before the hub is asked. The budget is spent first, then `payment-hub-acl` `POST /hub/v1/proxy-lookups` is called outside any transaction. The lookup stores the hub's own reference and bank code; the response carries the masked proxy and name only, never `bankCode` or `accountNumber`. It expires at the earlier of the hub's expiry and `payments.proxy-lookup.validity`. A replay with the same key answers the stored lookup without asking the hub again. SGQR payloads in resolve mode come with #293.

A `PROXY` creditor on `POST /api/v2/payment-orders` quotes `proxyLookupId`. Where the payment type has `payments.v2.payment-types.<type>.name-check: REQUIRED` (`SG_P2P` by default), the lookup must be a resolve-mode lookup of the order's party. The order stores the method, the masked proxy, the lookup id and the masked name; an account or bank code in the request is dropped. At `:submit-to-hub` the lookup must be confirmed and unexpired (`409 PAYMENT_STATE_CONFLICT` otherwise, nothing sent), and the hub receives its own lookup reference as `creditor.proxyLookupId`.

```bash
curl -s -X POST localhost:8082/api/v1/proxy-lookups -H "Authorization: Bearer $TOKEN" -H 'Idempotency-Key: r1' \
  -H 'Content-Type: application/json' -d '{"partyId":"C-1001","method":"PAYNOW_MOBILE","value":"+6591234567"}'
# 201 {"lookupId":"pxl_01J...","method":"PAYNOW_MOBILE","proxyValue":"*******4567","payeeNameMasked":"TAN W** M***","onUs":false,...}
```

