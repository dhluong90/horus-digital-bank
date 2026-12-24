# core-acl

Anti-corruption layer to the bank's core (ADR-0008, D-079, D-080). It serves `libs/adapter-sdk/api/core-acl.yaml` to `payments`: account read (status, restrictions, balances, and the owner `customerId` and `productCode` the core knows), the place, find-by-reference and release of channel holds, and Money Lock liens (place, list, release under the restriction the lien carries; #347). Port 8091. Own database `core_acl`, schema `core_acl`. The core is the book of record, so the ACL keeps only the idempotency answers (`cac_idempotency`) and an append-only message log (`cac_message_log`). It publishes no events (design 7.7).

The backend is chosen by the bank profile (`acl.core.backend`). The only backend today is `simulated`: a core in memory, one per tenant, seeded with the demo core's accounts, with a control API (`api/simulator-control.yaml`). A restart resets the test core. `ledger` still uses the Node demo core (`core-mock`) until it is removed.

## How it behaves

- Every call is logged before it is sent, and the core is called outside any transaction.
- A replay with the same key and body returns `200` with `Idempotency-Replayed: true`.
- **After a `504`, a call with the same key never places a second hold blind.**
  - If the core has native idempotency (capability 2), the ACL resends the call with the same key.
  - If it does not (the "old core"), the ACL first looks the hold up by reference (capability 7), and places it only if the core never received the first call.
- **Billers and figures (#310).** `GET /core/v1/billers` lists the billers the card and loan processor serves, each with the settlement account the money goes to. `POST /core/v1/billers/{billerCode}:read-figures` takes the card number or loan reference in the body and returns only the figures the processor has (statement balance, minimum due, instalment, due date); an unknown reference is a uniform `404`. The simulated core seeds `OWN-CARD` and `OWN-LOAN` under `acl.core.simulated.billers`. A settlement account at this bank must also be in `acl.core.simulated.accounts`: the simulated hub credits it when a bill settles and refuses the bill with `AC01` when it is missing (#622). The seeded ones belong to `BANK-GL`, start at zero and have no holder name. The reference is personal data and is never logged.
- Releasing a hold that is already released is a `200` no-op. A consumed or expired hold is `409 CORE_HOLD_STATE_CONFLICT`.
- **The simulated hub shares this core's books (#348).** When the hub's core link is on, the hub reads `GET /core/v1/simulator/accounts/{id}` for its funds check and books settled payments, returns and inbound credits with `POST /core/v1/simulator/accounts/{id}/bookings`. Both calls are on the control API, need `svc:core-acl.simulate` and act on the caller's tenant.
  - Each booking reference is booked once: a replay answers `200` with `replayed: true`, and the same reference with another body is `409 CORE_BOOKING_REFERENCE_CONFLICT`.
  - A debit that names an active hold consumes it.
  - A booking does not refuse a debit for funds and can take the balance below zero, except that a debit may never take it below the active liens (`422 CORE_FUNDS_LOCKED`): the funds check is the hub's, at submission. `POST /core/v1/simulator:reset` forgets the tenant's bookings with its holds.

## Run locally

`make demo` from the repository root, then `tools/demo-acl.sh`. To run the service alone: `mvn -pl adapters/core-acl spring-boot:run`, with PostgreSQL and Keycloak reachable.

## Environment

| Variable | Default | Meaning |
|---|---|---|
| `PORT` | 8091 | HTTP port |
| `DB_URL`, `DB_USER`, `DB_PASSWORD` | local `core_acl` database | PostgreSQL connection |
| `OIDC_ISSUER`, `OIDC_JWKS_URI` | empty | Keycloak realm `horus-bank` |
| `OIDC_AUDIENCE` | core-acl | required token audience |
| `OIDC_ALLOWED_CLIENTS` | payments-svc,acl-demo | clients (`azp`) that may call |
| `ACL_CORE_BACKEND` | simulated | the core backend |
| `ACL_SIMULATOR_CONTROL_ENABLED` | false | expose `/core/v1/simulator` (demo and tests only) |

The seeded accounts and the default capabilities are in `acl.core.simulated.*` in `application.yml`.

**Simulator switches refuse to start outside a simulator run.** `ACL_SIMULATOR_CONTROL_ENABLED` may be `true` only when the backend is `simulated` **and** the Spring profile `simulator` is active (`SPRING_PROFILES_ACTIVE=simulator`). Otherwise the service fails at startup with a message naming the switch (`SimulatorGuard`). The control API controller also carries `@Profile("simulator")`. `deploy/compose.yml` sets the profile for the laptop demo; no bank deploy should.

Scopes: `svc:core-acl.read`, `svc:core-acl.write` (contract), `svc:core-acl.simulate` (control API).

## Sample requests

```bash
TOKEN=$(curl -s -d grant_type=client_credentials -d client_id=acl-demo -d client_secret=horus-acl-demo \
  http://localhost:8180/realms/horus-bank/protocol/openid-connect/token | jq -r .access_token)
curl -s -H "Authorization: Bearer $TOKEN" http://localhost:8091/core/v1/accounts/100-200001-1
curl -s -H "Authorization: Bearer $TOKEN" -H 'Content-Type: application/json' -H 'Idempotency-Key: pmt_DEMO1:hold' \
  -d '{"accountId":"100-200001-1","amount":{"currency":"SGD","amountMinor":12500},"reference":"pmt_DEMO1"}' \
  http://localhost:8091/core/v1/holds
curl -s -H "Authorization: Bearer $TOKEN" 'http://localhost:8091/core/v1/holds?reference=pmt_DEMO1'
# Control API (ACL_SIMULATOR_CONTROL_ENABLED=true): what the linked hub books when HUB-20261209-000001 settles
curl -s -H "Authorization: Bearer $TOKEN" -H 'Content-Type: application/json' \
  -d '{"reference":"HUB-20261209-000001","direction":"DEBIT","amount":{"currency":"SGD","amountMinor":12000}}' \
  http://localhost:8091/core/v1/simulator/accounts/100-200001-1/bookings
```

## Entries (account activity, #322)

`GET /core/v1/accounts/{accountId}/entries` returns posted entries newest first by cursor, for the owner only (`404 CORE_ACCOUNT_NOT_FOUND` otherwise). Counterparty names are masked (`T*** W***`); payer notes and descriptions are cleaned and cut at 35 characters. The simulator records an entry for every booking and hold capture; the control API (`simulator-control` 1.3.0) books one leg per reference and direction, so a book transfer is one reference with a debit on one account and a credit on another (#591), and accepts `entryType`, `counterpartyName`, `payerNote`, `description` and `endToEndId` on a booking. `acl.core.simulated.earliest-entry-date` bounds how far back the simulator answers.
