# payment-process

Runs the `payment-order` process on the HORUS Process Engine and applies the `pay-limits` rule set of the HORUS Rule Engine, then drives `payments` and `ledger`. Port 8081 (internal; not routed at the edge). Own database schema `payment_process`: the engines' prefixed tables plus `pp_payment_case`.

Flow of an internal transfer: record the case, evaluate `pay-limits` (over the daily limit: reject, no hold), place the hold, capture (post the journal), complete the order. A refused hold rejects the order. Every start is idempotent on `Idempotency-Key`.

## Run locally

`make demo` from the repository root. Cockpit: http://localhost:8081/bpm/cockpit, users `ops` (read), `maker` (drafts a rule change) and `checker` (approves it), password from `HORUS_DEMO_PASSWORD` (dev profile only).

## Environment

| Variable | Default | Meaning |
|---|---|---|
| `PORT` | 8081 | HTTP port |
| `DB_URL`, `DB_USER`, `DB_PASSWORD` | local payment_process database | PostgreSQL connection |
| `OIDC_ISSUER`, `OIDC_JWKS_URI` | empty | Keycloak realm `horus-bank`; the service refuses to start without a JWKS address |
| `PAYMENTS_URL`, `LEDGER_URL` | localhost:8082, localhost:8083 | downstream services |
| `SERVICE_TOKEN_URI`, `SERVICES_CLIENT_ID`, `SERVICES_CLIENT_SECRET` | empty, `payment-process-svc`, empty | client-credentials sign-in for the engine steps; the client holds `svc:payments.*`, `svc:ledger.*` and `svc:on-behalf` |
| `OIDC_AUDIENCE`, `OIDC_ALLOWED_CLIENTS` | `payment-process`, `payments-bff-svc` | the audience and calling clients (`azp`) this service accepts; a customer token has neither, so `/process/**` and `/api/bpm/**` refuse it |
| `LIMIT_ZONE` | `Asia/Singapore` | time zone in which a day ends; a declined payment reports the next midnight there as `limit.resetsAt` |
| `SPRING_PROFILES_ACTIVE` | none | `dev` activates the cockpit operator, the development tenant `bank-a` and the seeding of `pay-limits` through maker-checker |
| `HORUS_DEMO_PASSWORD` | empty | password of the demo cockpit operator (dev only) |
| `SESSION_COOKIE_SECURE` | true | set false for the plain-http laptop demo |
| `COCKPIT_ENVIRONMENT` | demo | label shown in the cockpit |

The daily limit (S$3,000.00 for an internal transfer) lives in `src/main/resources/rules/pay-limits.yaml`; change it through the rule engine, not in code.

## Sample

```bash
curl -s -H "Authorization: Bearer $TOKEN" -H 'Idempotency-Key: k1' -H 'Content-Type: application/json' \
  -d '{"paymentType":"INTERNAL_TRANSFER","debtorAccountId":"acc_...","creditorAccountId":"acc_...","instructedAmount":{"currency":"SGD","amountMinor":10000}}' \
  localhost:8081/process/v1/payments        # 202, replay 200 with Idempotency-Replayed: true
```
