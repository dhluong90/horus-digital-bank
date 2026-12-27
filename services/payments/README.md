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
| `OIDC_AUDIENCE`, `OIDC_ALLOWED_CLIENTS` | payments, `payment-process-svc,customer-bff-svc,payments-operator` | token audience and the clients (`azp`) that may call |
| `PAYMENTS_CREDITOR_KEYS_FILE` | none | path of a file the secret store mounts (a Kubernetes Secret volume), in properties form: `active.<tenant>=<kid>` and `key.<tenant>.<kid>=<base64, 32 bytes or more>`; the same keys as payment-process (`PROCESS_CREDITOR_KEYS_FILE`), readable only by those two service accounts. They bind an overseas order to the customer's step-up (ADR-0014). A retired key stays for at least the longest `PENDING_AUTH` life plus the step-up token life. Read again when the file changes. With no file, an overseas order is refused `503 CREDITOR_BINDING_UNAVAILABLE`. Never put a key in configuration, compose or an image |
| `PAYMENTS_BILL_REFERENCE_KEY` | none, required | secret of at least 32 characters; the customer's bill reference (it can be a card number) is sealed with AES-256-GCM under a key derived from it, never stored in clear. Set it from the vault; changing it makes sealed references of orders still in flight unreadable |
| `PAYMENTS_BUSINESS_ZONE` | Asia/Singapore | the day boundary for daily totals |
| `payments.limit-channels` | MOBILE,WEB | the channels a bank cap or a limit reservation may name, besides ALL |
| `EVENTS_RELAY_ENABLED` | true | turn off only in tests |
| `PAYMENT_HUB_ACL_URL`, `CORE_ACL_URL` | localhost:8092, localhost:8091 | the two anti-corruption layers |
| `SERVICE_TOKEN_URI`, `PAYMENTS_SVC_CLIENT_ID`, `PAYMENTS_SVC_CLIENT_SECRET` | empty, `payments-svc`, empty | client-credentials sign-in for the ACL, iam and customer calls. The default token (ACLs) holds only `svc:payment-hub-acl.read/write` and `svc:core-acl.read/write`; iam gets its own token (`payments.v2.service-auth.iam-scope`, default `svc:iam.step-up.consume svc:on-behalf`) and the customer service another (`payments.v2.service-auth.customer-scope`, default `svc:customer.read svc:customer.payee.first-payment svc:on-behalf`), all optional client scopes in the realm (ADR-0010, #398). `payments-bff-svc` holds `svc:payments.customer.read/write`, which open only the customer-facing endpoints (limits, money locks, proxy lookups and registrations, participants, holder name), not orders, controls or account facts (#400) |
| `IAM_URL`, `IAM_CONNECT_TIMEOUT`, `IAM_READ_TIMEOUT` | localhost:8087, PT2S, PT3S | iam, for spending the customer's step-up when an order is signed; unreachable or slower than the timeout means nothing is signed |
| `PAYMENTS_ORDER_SIGN_ACTION` | `PAYMENT_ORDER_SIGN` | the iam step-up action an order signature consumes |
| `CUSTOMER_URL`, `CUSTOMER_CONNECT_TIMEOUT`, `CUSTOMER_READ_TIMEOUT` | localhost:8084, PT2S, PT3S | customer, to check a PayNow mobile number or NRIC is the customer's own (#295); unreachable means nothing is registered |
| `PAYMENTS_PROXY_REGISTER_ACTION` | `PROXY_REGISTER` | the iam step-up action a PayNow registration consumes; binding proxyType, proxyValue, accountId |
| `BALANCES_DEADLINE`, `BALANCES_CORE_CONCURRENCY` | `PT5S`, `8` | one deadline per balances query (then `503 CORE_UNAVAILABLE`) and the most core balance reads in flight on one replica |
| `HUB_EVENTS_CONSUMER_ENABLED`, `HUB_EVENTS_TOPIC`, `HUB_EVENTS_GROUP_ID` | false, `payment-hub-acl.events.v1`, `payments` | the inbox for hub status events |
| `PAYMENTS_HOLD_PATTERN` | A | `holds.pattern` of the bank profile: A, the hub checks funds; B, a channel hold through core-acl at authorise |
| `PAYMENTS_HOLD_RELEASE_LEASE` | PT1M | pattern B: how long one replica owns a hold it claimed for release before another replica may claim it |
| `PAYMENTS_VALID_UNTIL_INSTANT`, `PAYMENTS_CLOCK_SKEW_GRACE` | PT15M, PT60S | `validUntil` of an instant submission and the grace before a "not found" is final |
| `PAYMENTS_SCHEDULING_WEEKEND`, `PAYMENTS_SCHEDULING_HOLIDAYS` | SATURDAY,SUNDAY; the bank's holidays (sample dates) | the working-day calendar (D-111): a payment dated on a weekend or holiday runs on the next working day; a repeat keeps its own date. Holidays are ISO dates, comma-separated |
| `PAYMENTS_SCHEDULING_CALENDAR_THROUGH` | 2027-12-31 | the last day the holiday list is known to cover; a repeat that falls after it logs a warning (the list must be extended before then) |
| `PAYMENTS_SCHEDULING_CATCH_UP_DAYS` | 3 | catch-up after an outage: an occurrence overdue by up to this many days still runs, flagged `late`; an older one is not paid and `occurrence-missed.v1` tells the customer |
| `PAYMENTS_SCHEDULING_REFERENCE_RETENTION` | P7D | how long the sealed bill reference of a finished repeating payment is kept after it ends before the job deletes it |
| `PAYMENTS_SCHEDULING_MAX_DAYS_AHEAD` | 366 | how far ahead a payment may be dated; later answers `422 EXECUTION_DATE_TOO_FAR` |
| `PAYMENTS_SCHEDULING_ACTIVATION_ENABLED`, `_INTERVAL`, `_INITIAL_DELAY`, `_BATCH` | true, PT30S, PT30S, 100 | the job that moves a scheduled order to INITIATED on its day and publishes `payments.order.activated.v2` |
| `PAYMENTS_SCHEDULING_OCCURRENCES_ENABLED`, `_INTERVAL`, `_INITIAL_DELAY`, `_BATCH` | true, PT30S, PT30S, 100 | the job that publishes `payments.standing-instruction.occurrence-due.v1` when a repeating payment's next day comes |
| `PAYMENTS_PROXY_LOOKUP_VALIDITY` | PT15M | how long a proxy or QR lookup stays usable; refused at start-up above PT24H |
| `PAYMENTS_PROXY_LOOKUP_TENANT_MAX` | 1000 | lookups all parties of one tenant may make together in one window; a client that rotates party ids meets it and gets the same `429` (#390) |
| `PAYMENTS_PROXY_RECHECK_MAX` | 3 | how many times one order may re-check its proxy payee at the hub on `:submit-to-hub` (#384); the next submit answers `409 PROXY_LOOKUP_MISMATCH` without calling the hub. Counted per order in `pay_proxy_lookup_budget` under the reserved party id `~recheck:<paymentId>`, one row per order |
| `PAYMENTS_PROXY_LOOKUP_MAX`, `PAYMENTS_PROXY_LOOKUP_WINDOW` | 10, PT1M | lookup budget of one party per tenant; the next lookup in the window answers `429 PROXY_LOOKUP_RATE_LIMITED` with `Retry-After` |
| `PAYMENTS_OWN_BANK_NAME_PAYABLE_STATUSES`, `PAYMENTS_OWN_BANK_NAME_BLOCKING_RESTRICTIONS` | ACTIVE, CREDIT_BLOCKED | `GET /api/v1/accounts/{accountId}/holder-name` (#370) shows the holder's name only for an account in a payable status with no blocking restriction; any other account, and an unknown one, gets one identical `422 ACCOUNT_NAME_UNAVAILABLE`. It spends the same lookup budget as a proxy lookup. A hub that is slow answers `504 HUB_TIMEOUT` and one that is down `503 HUB_UNAVAILABLE` on `createProxyLookup` (#371); neither stores a lookup, creates a payment or holds money. |
| `PAYMENTS_ON_US_BANK_CODES` | HORUSSGSG | this bank's codes at the hub, comma-separated; a proxy the hub resolves to one of them is on-us |
| `PAYMENTS_MONEY_LOCK_ENABLED` | false | `features.moneyLock` of the bank profile (#306). Off answers `404 FEATURE_NOT_ENABLED` and runs no release job |
| `PAYMENTS_RECALL_ENABLED` | true | `features.recalls` of the bank profile (ADR-0013). Off answers a new recall request `422 RECALL_NOT_ALLOWED`; open cases are still decided, sent and drained |
| `HELD_PAYMENT_EXPIRY_HOURS` | 24 | `heldPayment.expiryHours` of the bank profile (#674, D-146): hours from a hold for a check to its end, 1 to 720. The end is fixed when the hold begins, so a change applies to payments held after it. payment-process reads the end from the order and has no copy of the value |
| `PAYMENTS_MONEY_LOCK_UNLOCK_WAIT` | PT48H | `moneyLock.unlockWaitHours` of the bank profile: the wait between a proved unlock request and the release (D-102; our choice, not a MAS rule) |
| `PAYMENTS_MONEY_LOCK_UNLOCK_ACTION` | `MONEY_LOCK_UNLOCK` | the iam step-up action an unlock consumes; iam must list it in its `actions` (binding lockId, accountId, currency, amountMinor) |
| `PAYMENTS_MONEY_LOCK_INITIAL_DELAY`, `_RELEASE_INTERVAL`, `_RELEASE_BATCH`, `_RELEASE_LEASE` | PT30S, PT10S, 20, PT2M | how long after start-up the release job (and the PLACING sweep) first runs, how often it runs, how many locks one run claims, and how long a replica owns a claimed lock |
| `PAYMENTS_CUSTOMER_LIMITS_ENABLED` | false | `features.customerLimits` of the bank profile (#300). Off answers `404 FEATURE_NOT_ENABLED` on the customer-limit routes and runs no apply job; limits already set stay in force for payments |
| `PAYMENTS_CUSTOMER_LIMITS_TYPES` | `SG_P2P,SG_FAMILY_ALLOWANCE,SG_FAST,BILL_PAYMENT` | the `limitType` values of the `pay-limits` rule set a customer can set a limit for; any other type is `404 LIMIT_TYPE_UNKNOWN` |
| `payments.limit-types` (`application.yml`) | the `limitType` values of the `pay-limits` rule set | what a bank cap can be set on; any other name is refused with `422`, because no payment would meet the cap (#641) |
| `payments.limit-type-aliases` (`application.yml`) | `SG_BILL: BILL_PAYMENT`, `SG_FAST_ACCOUNT: SG_FAST`, `SG_INTERNAL_OWN: INTERNAL_TRANSFER` | other names of a limit type (#641): counters, bank caps and customer limits of both names are one, and the stricter wins where both are stored. An order of the other name counts under the limit even while an older `pay-limits` is published; the log then warns |
| `PAYMENTS_CUSTOMER_LIMITS_CURRENCY` | `SGD` | currency of customer limits; it must match the currency of the bank caps |
| `PAYMENTS_CUSTOMER_LIMITS_RAISE_WAIT` | PT24H | `customerLimits.raiseWaitHours` of the bank profile: the wait between a confirmed raise and the day it counts (D-104; our choice, not a regulated figure) |
| `PAYMENTS_MANDATES_APPROVE_ACTION` | `MANDATE_APPROVE` | the iam step-up action an approval of a GIRO direct debit consumes (binding mandateId, currency, amountMinor; #313) |
| `PAYMENTS_MANDATES_RAISE_LIMIT_ACTION` | `MANDATE_LIMIT_RAISE` | the iam step-up action a limit raise consumes (binding mandateId, currency, amountMinor of the new limit); lowering needs none (D-112) |
| `PAYMENTS_MANDATES_CANCEL_ACTION` | `MANDATE_CANCEL` | the iam step-up action a cancel consumes (binding mandateId) |
| `PAYMENTS_MANDATES_RECENT_DEBITS` | 3 | how many of the hub's latest debits are shown under each direct debit (1 to 10) |
| `PAYMENTS_MANDATES_GROUP_ID` | `payments-mandates` | consumer group of the hub's mandate and debit events; it must differ from the order consumer's group so both see every event |
| `PAYMENTS_CUSTOMER_LIMITS_RAISE_ACTION` | `CUSTOMER_LIMIT_RAISE` | the iam step-up action a raise consumes; iam must list it in its `actions` (binding limitType, currency, amountMinor) |
| `PAYMENTS_CUSTOMER_LIMITS_INITIAL_DELAY`, `_APPLY_INTERVAL`, `_APPLY_BATCH` | PT30S, PT1M, 50 | when the apply job first runs, how often, and how many raises one run applies |
| `PAYMENTS_LIMITS_EXPIRY_SWEEP_ENABLED`, `_INTERVAL`, `_INITIAL_DELAY`, `_BATCH` | true, PT30S, PT30S, 100 | the sweep that gives the daily limit back for reservations past their expiry that never reached the hub (pinned, in-flight ones are never touched) |

A v2 order's daily limit reservation is pinned when the order is handed to the hub, so the 30-minute reservation TTL
never gives back the amount of a payment in flight. It becomes `CONSUMED` when the order settles (and stays consumed on a
return) and is released when the order fails, is rejected or expires, in the same transaction as the order's state change.

Account facts for payment validation (`GET /api/v1/accounts/{accountId}/facts`: owner, product, currency, status, restrictions; no balance) are read from the bank's core through `core-acl` on every call, in the caller's tenant; nothing is stored. An account the core does not know is `404 ACCOUNT_NOT_FOUND`; a core that does not answer is `503 CORE_UNAVAILABLE` (D-080, #355). Only `payment-process-svc` holds `svc:payments.read` (`ServiceOnlyScopeTest` checks the demo realm), because that scope is what separates "not found" from "owned by someone else". Residual risks: the core names one owner per account, so joint accounts are not modelled; the endpoint has no per-client rate limit and no read audit yet, tracked in #390.

Balances for the customer app (`POST /api/v1/accounts/balances:query`, D-098, #403): `customer-bff` names a `customerId` and up to 50 core account ids; `payments` reads each one from the core through `core-acl` in the token's tenant and answers balance, available balance, product and `asOf` for the accounts whose core owner is that customer. Other ids are left out silently. Nothing is stored (D-080 stands). A down core is `503 CORE_UNAVAILABLE` with no balance. Only `customer-bff-svc` holds `svc:payments.balances.read` (`ServiceOnlyScopeTest`). The caller must name the customer it acts for in `X-Customer-Id` (with `svc:on-behalf`) and `customerId` must be that customer: no customer context is `403 CUSTOMER_MISSING`, a different one is `403 CUSTOMER_MISMATCH` (#407). The per-id core reads run on a bounded pool shared by all queries (`BALANCES_CORE_CONCURRENCY`, default 8 per replica) under one deadline per query (`BALANCES_DEADLINE`, default `PT5S`); past it the answer is `503 CORE_UNAVAILABLE` with no balance and no hint of which ids were slow. `asOf` is the payments clock when the core was read, not a core timestamp. Per-client rate limit and read audit for this endpoint are tracked in #390. `OIDC_ALLOWED_CLIENTS` defaults to `payment-process-svc,customer-bff-svc`. One core read per id; a batch read in `core-acl` is a follow-up if a real core needs it.

The service is called with the service-client token of `payment-process` (scopes `svc:payments.read` and `svc:payments.write`, audience `payments`, client `payment-process-svc`; env `OIDC_AUDIENCE`, `OIDC_ALLOWED_CLIENTS`). See `api/openapi.yaml`. Storing an already resolved proxy lookup (record mode of `POST /api/v1/proxy-lookups`) also needs `svc:payments.proxy-record`, which no client holds by default; grant it only to a tool that seeds lookups, never to a channel-facing client. Contract scopes map to Spring authorities by prefix: `payments:read` is `SCOPE_svc:payments.read`, `payments:write` is `SCOPE_svc:payments.write` and `payments:proxy-record` is `SCOPE_svc:payments.proxy-record`. The record-mode scope is also listed on the operation as `x-horus-required-scopes-record-mode`, because the `security` block can only show the scope every call needs.

## Money Lock (#306, D-102)

`/api/v1/money-locks` (contract 0.7.0), called by the channel BFF for the customer in `X-Customer-Id`. All writes take an `Idempotency-Key`; a replay answers the first result.

- `POST` locks an amount of the customer's own account: a lien in the core through `core-acl` (contract 1.2.0) with release restriction `STEP_UP`. Locking applies at once. One active lock per account. The lock id is derived from tenant, customer and key and is also the core's idempotency reference, so a retry after a timeout finds the same lien.
- `GET` lists the active locks with `balance` and `availableBalance`, computed here as the balance less the active liens the core lists (the BFF never subtracts, nothing is stored). A lien the core released by itself (a branch release inside the bank's core) is recorded as released and drops out.
- `POST /{lockId}:request-unlock` spends the customer's step-up at iam (`MONEY_LOCK_UNLOCK`), moves the lock to `UNLOCKING` and sets `unlockAt` = now + the wait (default 48 hours). The funds stay locked until then.
- `POST /{lockId}:cancel-unlock` keeps the lock and needs no step-up; it is refused once `unlockAt` has passed.
- The release job (tenant-scoped rows, `FOR UPDATE SKIP LOCKED` claims with a lease) frees the lien when the wait has elapsed. The core releases on the caller's word, so this service is the control: it asks the core only for a lock that holds the recorded iam proof (authorisation reference and method), writes the audit row `RELEASE_AUTHORISED` with that proof before the call, and names the restriction the lien was placed with. A lock without a proof is never released and is audited as `RELEASE_REFUSED_NO_PROOF`.
- Paying from a locked account: the core lists `LIEN_PRESENT` among the account's restrictions while a lien holds funds. Payments leaves that one out of the account facts it serves, because it is a note and not a block; any other restriction still blocks. A payment inside the available amount goes through. A payment that the hub refuses for funds, when the balance would cover it but the active liens would not, is refused with `FUNDS_LOCKED` and the locked-money wording; if the core cannot be read for this, the plain `INSUFFICIENT_FUNDS` stands. Lien reads ask the core for at most 50 liens (its limit).
- `tools/demo-money-lock.sh` runs the AT-12 steps against `make demo-up`.
- Every state change writes a row to `pay_money_lock_audit` (append-only: a trigger refuses update and delete) and an outbox event `payments.money-lock.{locked,unlock-requested,unlock-cancelled,released}.v1` in the same transaction.

Not in this issue: the `payments-bff` routes for screens 29 to 36, the payment-process step that shows "some of your money is locked", and the branch and call-centre unlock (#466). iam must list `MONEY_LOCK_UNLOCK` in its step-up `actions` (the `actions` list of `StepUpProperties`; follow-up, not done here) before the unlock works against a real iam.

## Signing an order with the customer's step-up (#381)

`POST /api/v2/payment-orders/{paymentId}:sign` takes only `{"stepUpToken": "sut_..."}`. The token is what iam gave the customer after "Confirm it's you" (ADR-0010).

1. `payments` reads the order and requires `PENDING_AUTH`. Any other state answers `409 PAYMENT_STATE_CONFLICT`, and the token is not spent.
2. It rebuilds the binding from the stored order: `paymentId`, `debtorAccountId`, `creditorRef`, `currency` and `amountMinor`.
   - `creditorRef` is the account number, with `bankCode:` in front for another bank.
   - For a proxy it is the `proxyLookupId` and for a biller the `billerCode`.
   - For an overseas beneficiary it is the keyed digest stored when the order was accepted (`OVERSEAS1:<kid>:<HMAC-SHA256 hex>`, ADR-0014), never the IBAN, the account number or the proxy value. It covers the tenant, the payment id, the type and the whole creditor; payments made it from the bytes it received and checked it against the one payment-process sent (`422 CREDITOR_BINDING_MISMATCH`, one message, no field named, counted in `payments.overseas.binding.mismatch`). A key id that is no longer held, or an order with no digest, answers `503 STEP_UP_UNAVAILABLE` before iam is called, and there is no fallback to a plain binding.
3. It calls iam `consumeStepUp` outside any transaction, with the `payments-svc` token. The order's party goes in `X-Customer-Id`, and the Idempotency-Key is derived from the order and the sign key.
4. In one transaction it locks the order and checks `PENDING_AUTH` again. It then records the single use of the `authorisationRef` in `pay_step_up_use` (primary key tenant + reference), signs the order with the reference, method and time from iam, and writes `payments.order.signed.v2` to the outbox.

After the digest the order is fixed: the beneficiary, bank, quote, amount, debit account and type of an overseas order cannot change (no service path, and a trigger, migration V48), and a bound quote cannot change or be deleted. The rate, fee and total are locked at accept: the quote is not read again at sign, so an order whose quote lapsed while the customer confirmed still signs at the accepted rate (the quote expiry is enforced before the hub submission).

Refusals:

- iam refuses the token (another amount, another order, expired or already used): `422 STEP_UP_INVALID`, and the order stays `PENDING_AUTH`.
- A reference that has already signed an order, this one or another: `422 STEP_UP_INVALID`.
- iam cannot be reached, times out, answers 5xx or refuses the service token: `503 STEP_UP_UNAVAILABLE`. Nothing is signed, and the same call may be repeated with the same key.
- A replay with the same key answers the first result and does not call iam again.

Authorising after the signature (`:authorise`):

- payments does not take the orchestrator's word that step-up was not needed. Each payment type in `payments.v2.payment-types` may set `signature-required-from` (for example `"1000.00 SGD"`). From that amount, an order with no `authorisationRef` answers `409 CONTROL_OUTCOME_MISSING` with the violation field `STEP_UP`, even if `:request-authorisation` was never called. An order in another currency than the floor's also needs a signature. The service refuses to start when a floor is blank, not positive or in an unknown currency, and logs the effective floors at startup. `StepUpFloorContractTest` parses this file and `pay-step-up.yaml` and fails the build when a floor is above the rule set's threshold or missing for a type that has one.
- The defaults mirror the amount thresholds of the `pay-step-up` rule set: S$1,000.00 for `SG_P2P`, `SG_FAST`, `SG_FAST_ACCOUNT` and `BILL_PAYMENT`, S$5,000.00 for `INTERNAL_TRANSFER`, none for own transfers. Keep each floor at or below the rule set's threshold.
- First payment to a payee (#294, ADR-0009): when an order names a `payeeId`, `:authorise` asks `customer` (`GET /api/v1/payees/{id}/facts`, before any lock) whether the payee is the party's, whether its saved account or proxy value is the order's creditor, and whether it is still new. A new payee, an unknown or foreign id, a creditor that does not match, or `customer` unreachable all count as a first payment: `409 CONTROL_OUTCOME_MISSING` until the order is signed. Once signed, payments tells `customer` (`.../first-payment`, key `first-payment:{paymentId}`), so the next payment to the same payee needs no step-up; a failed call leaves the payee new (safe side). Settings: `payments.v2.customer.url`, `connect-timeout`, `read-timeout`; env `CUSTOMER_URL`. Orders without `payeeId` are unchanged. The BFF create-payment request takes an optional `payeeId` and passes it through payment-process to here. The `first-payment` call uses the `payments-svc` token with `svc:customer.payee.first-payment` (no `svc:customer.write`).
- Residual risk: below the floor, step-up for a new payee or a scam signal is decided only by the `pay-step-up` rule set in payment-process. A caller holding `svc:payments.write` that skips that decision can authorise such an order unsigned.
- payment-process waits for the customer's step-up (#409): it moves the order to `PENDING_AUTH`, waits for the token and calls `:sign`, then `:authorise`. The contract `contracts/paymentprocess/sign_*.yml` pins `:sign` for payment-process (200, `422 STEP_UP_INVALID`, `503 STEP_UP_UNAVAILABLE`).

The deprecated v1 `:authorise` does not take `authorisationRef` or `authMethod` from the caller (`422 AUTHORISATION_REF_NOT_ACCEPTED`). It refuses an order in `PENDING_AUTH` with `422 STEP_UP_REQUIRED`, because v1 has no sign path.

Sample, with the local stack running:

```
curl -s -X POST localhost:8082/api/v2/payment-orders/pmt_01JD00000000000000000000S1:sign \
  -H "Authorization: Bearer $SERVICE_TOKEN" -H "Idempotency-Key: sign-1" -H "Content-Type: application/json" \
  -d '{"stepUpToken":"sut_..."}'
```

## Scheduled and repeating payments (#311, #312, D-089, D-111)

Which payment types may be dated or repeated is configuration: `payments.v2.payment-types.<TYPE>.schedule` is `NONE` (default), `ONE_OFF` or `RECURRING`; a type that does not allow it answers `422 SCHEDULE_NOT_ALLOWED`. An order with a later `requestedExecutionDate` is stored `SCHEDULED` and counts towards the daily total of its own day. On that day the activation job moves it to `INITIATED` and publishes `payments.order.activated.v2`; the Process layer then runs every check again, so nothing is trusted from the day it was asked for. `POST /api/v2/payment-orders/{paymentId}:cancel` (the customer's own order, by its id) ends a scheduled order before its day (`payments.order.cancelled.v2`).

A request with `schedule.recurrence` also creates a standing instruction (`sti_<ULID>`) owned by this service: its first order is occurrence 1, the occurrence job announces each later one (`occurrence-due.v1`, no personal data in the event), and the Process layer makes that payment through the standard process. `GET /api/v1/standing-instructions`, `:skip` (the next one only) and `:stop` are for the owner; every change writes an append-only audit row. Amending a plan is not built: stop it and make a new one. A repeat of a bill is kept with its reference sealed (AES-256-GCM, key from `PAYMENTS_BILL_REFERENCE_KEY`), cleared when the plan stops or completes, and read back only by the Process layer on the day (`GET .../bill-reference`, audited).

Catch-up policy after an outage: an occurrence overdue by at most `catch-up-days` is announced late (`late: true`) and paid; an older one is marked missed (audit row plus `occurrence-missed.v1` with `customerAlert: MANDATORY`) and the plan moves on. Skip, stop and a missed occurrence always alert the customer (D-122). A Process-layer start that cannot run an announced occurrence reports it with `POST .../occurrences/{n}:miss`. A repeated `:cancel` on an order returns the first answer (200). Follow-up: a per-tenant holiday calendar (today one list for the whole service) is not built; each tenant needs its own list.

## Repeat-payment lookup (#303)

`GET /api/v2/payment-orders/{paymentId}/duplicate` tells the payment process whether the same customer already sent the same payee, amount and type from the same debtor account inside the bank's window. Dedicated scope `svc:payments.duplicate-check`, held by `payment-process-svc` only; a customer token or `payments-bff-svc` gets `403`. The tenant comes from the token and the customer from the stored order; another user's payment is never matched or shown. Only the customer's own earlier order summary is returned (masked payee, amount, createdAt). Orders in `INITIATED`, `VALIDATED` (so two identical payments sent at once cannot both pass), `AUTHORISED`, `ROUTED`, `SENT`, `SETTLED` and `UNKNOWN` count. A PayNow proxy payee is compared by its real value. The window is `payments.duplicate-check.window` (env `PAYMENTS_DUPLICATE_WINDOW`, default `PT10M`, between `PT1S` and `P1D`), mirroring the profile's `duplicateCheck.windowMinutes`; the caller cannot set it.

## Call-back holds (#304, D-105)

A payment the process scores for a call-back is held at `POST /api/v1/callback-holds` (scope `svc:payments.write`, held by `payment-process-svc`). The hold keeps the limit reservation: it is pinned, so the expiry sweep never frees it. Until it ends the payment is neither sent nor released.

- Operators use `GET /api/v1/callback-holds`, `GET /api/v1/callback-holds/{paymentId}`, `POST ...:release` and `POST ...:cancel` (D-101). They need an operator session (the same rule as the kill switch: no `customer_id`, `azp` in `payments.operator.clients`, the role `payments.operator.role`, a user subject) and the scope `svc:payments.callback-ops`. Only the `payments-operator` client has the scope; it signs a person in with auth code and PKCE (no password grant), and the realm maps the scope to the realm roles `payments-ops-maker` and `payments-ops-checker` (#665). Customer, exchanged and service tokens get `403`. An operator whose subject is the hold's party cannot decide that hold (`403 OPERATOR_IS_PARTY`); maker-checker on these decisions is #307. A hold is due when the database clock says so, so every replica agrees. Release and cancel take an `Idempotency-Key`; cancel needs a reason. The actor is the token subject. A hold that is no longer `HELD`, or is past its time, answers `409 CALLBACK_HOLD_STATE_CONFLICT`. The operator users are seeded by #307.
- `POST ...:settle` (process) reads the hold and expires it when `holdExpiresAt` has passed, with the actor `system:hold-expiry`. The sweep `CallBackHoldExpiryJob` does the same for holds nobody asks about (`payments.callback-hold.expiry-sweep`, default on; `payments.callback-hold.batch`, default 50).
- Cancel and expiry cancel the payment and release the reservation in the same transaction. Every hold, release, cancel and expiry is written to `pay_callback_hold_audit` with the actor; the table blocks UPDATE, DELETE and TRUNCATE.
- Screening exemption audit (D-110, #309): `POST /api/v1/screening-exemptions` (scope `svc:payments.screening-exempt`, held by `payment-process-svc` only; a token with `svc:payments.write` alone gets `403`) records that an own-account payment skipped name screening. payments checks it against the order (same customer, same two accounts, and a payment type in `payments.screening-exemption.payment-types`, default `OWN_TRANSFER,INTERNAL_TRANSFER`; else `422 SCREENING_EXEMPTION_NOT_APPLICABLE`), then writes one append-only row, with the rule id and product list from `payments.screening-exemption.rule-id` (default `SCR-OWN-ACCOUNT-EXEMPT`) and `payments.screening-exemption.own-account-products` (default `EVERYDAY,SAVINGS`; keep it equal to `payment-process.screening.own-account-products`), never from the caller, to `pay_screening_exemption` (blocks UPDATE, DELETE and TRUNCATE) and the outbox event `payments.order.screening-exempted.v1` in one transaction. A retry returns the stored row. If the call fails, payment-process screens the payment.
- The customer-facing state (`HoldState`) carries only the status and the two times; the score and signals are in the operator's `HoldDetail` and are never sent to the process or a customer channel. Event `payments.callback-hold.<status>.v1` carries no score or signal either.

## Proxy and QR lookup controls

- **Lookup budget.** Every lookup with a `partyId` spends one unit of that party's budget, counted per tenant in PostgreSQL (`pay_proxy_lookup_budget`, one atomic upsert per attempt, committed on its own so a lookup that then fails still counts). A replacement store is a `ProxyLookupBudget` bean.
- **Hot row.** The tenant-wide ceiling (#390) is one row per tenant, `party_id` `~tenant`, updated by every lookup, own-bank name read and QR resolve of that tenant, so those updates queue on one row lock. At the default of 1000 lookups per minute that is harmless; a bank that raises `PAYMENTS_PROXY_LOOKUP_TENANT_MAX` far above that should watch lock waits on `pay_proxy_lookup_budget`, or supply a `ProxyLookupBudget` bean on another store. A client may not send a `partyId` starting with `~` (`422 VALIDATION_FAILED`): the prefix is reserved for this row and for the per-order re-check counters.
- **One "not found".** An unknown proxy and a known one that cannot be name-checked both answer `422 PROXY_NOT_FOUND` with the same fixed body.
- **No echo.** Problem `detail` and violations of every lookup error are fixed texts. They never contain the proxy value, the QR payload, a merchant name or a payee name, and `QR_PROXY_TYPE_UNSUPPORTED` never lists the supported proxy types. `QR_PAYLOAD_INVALID` names only `FORMAT`, `CRC` or `LENGTH`, in the violation code.
- **Closed QR decoder** (`SgqrDecoder`). Length bound (1024), CRC-16/CCITT-FALSE of tag 63 before any tag is read, every TLV length inside its value, two levels at most, no I/O.
- **PayNow kinds of a type (#695).** `payments.v2.payment-types.<type>.proxy-methods` lists the PayNow kinds (`PAYNOW_MOBILE`, `PAYNOW_NRIC`, `PAYNOW_UEN`, `SGQR`) a type takes, the same as its `methods` in the bank profile (`ProxyKindsMatchProfileTest` keeps them equal). A PROXY creditor whose lookup is of another kind (for a scanned QR also the method that resolved it) is refused with `422 PROXY_KIND_NOT_ALLOWED` when the order is created, before any hold. A type without the setting takes no PayNow payee, and an empty list stops the start. A recorded (record-mode) lookup carries no stored kind, so it is now refused for every type. **Upgrade:** a bank that added its own PayNow type must set `proxy-methods` on it before upgrading, or its PayNow payments are refused with `PROXY_KIND_NOT_ALLOWED`.
- **Party binding.** An order may use only a lookup of its own `partyId` (`422 PROXY_LOOKUP_MISMATCH`). A record-mode, unconfirmed or expired lookup never counts where the payment type has `nameCheck: REQUIRED` (`422 NAME_CHECK_REQUIRED`).

## Billers, including the bank's own card and loan (#310)

- `GET /api/v1/billers` lists the bank's registered billers and the processor's, read from core-acl (`CORE_ACL_URL`). A processor outage shows the bank's own list only.
- `POST /api/v1/billers/{code}:check-reference` checks format and, where the biller says so (`referenceCheck: LUHN`), the check digit. One refusal for both.
- `POST /api/v1/billers/{code}:read-figures` returns what the processor returned for the caller's own reference; `204` for anyone else's or when it has nothing. Reads per customer are limited.
- A biller settled at this bank (`ONUS`) must name an account the core holds, or the hub refuses the bill with `CREDITOR_ACCOUNT_INVALID`. The credit lands on that collection account (#622).
- An order with a `BILLER` creditor (kinds: D-087) stores the settlement destination from the directory at creation; the request never names it, and the response hides it and masks the reference. The reference is kept sealed while the order is in flight, with a masked form and a keyed blind index; the sealed copy is deleted when the order ends. The hub gets `REF <reference>` for a utility, and only the masked reference for the bank's own card or loan.

| Setting | Default | Meaning |
|---|---|---|
| `payments.billers.processor-directory` | `true` | Read the processor's billers from core-acl; `false` for a bank with none |
| `payments.billers.figures.max-reads` | `10` | Figure reads per customer in the window |
| `payments.billers.figures.window` | `PT1M` | The window |
| `payments.billers.processor-cache-ttl` | `PT30S` | How long the processor's biller list is reused. An order resolves its biller before its transaction opens and never calls the core inside it |

## Paying a PayNow proxy

Resolve mode of `POST /api/v1/proxy-lookups` takes `partyId`, a profile `method` and the proxy `value`. The method maps to the proxy type sent to the hub through `payments.proxy-lookup.methods` (default `PAYNOW_MOBILE: MOBILE`, `PAYNOW_NRIC: NRIC`, `PAYNOW_UEN: UEN`); any other method answers `422 PAYMENT_METHOD_UNKNOWN` before the hub is asked. The budget is spent first, then `payment-hub-acl` `POST /hub/v1/proxy-lookups` is called outside any transaction. The lookup stores the hub's own reference and bank code; the response carries the masked proxy and name only, never `bankCode` or `accountNumber`. It expires at the earlier of the hub's expiry and `payments.proxy-lookup.validity`. A replay with the same key answers the stored lookup without asking the hub again. 
**Scan to pay (#293).** With `method: SGQR` the body carries `qrPayload` instead of `value`. `payments` decodes the payload (`SgqrDecoder`), takes the directory method for the decoded proxy type from `payments.proxy-lookup.qr-methods` (profile `resolveWith`; default `SGQR`: MOBILE to `PAYNOW_MOBILE`, NRIC to `PAYNOW_NRIC`, UEN to `PAYNOW_UEN`) and resolves the proxy through the same hub path. A proxy type with no entry answers `422 QR_PROXY_TYPE_UNSUPPORTED`; a PayNow expiry date (tag 04) that is past in `payments.business-zone` answers `422 QR_EXPIRED`, before any hub call. The lookup keeps the merchant name, amount and reference of the QR and expires at the end of the QR's expiry day at the latest. The order that quotes the lookup must carry the fixed amount and reference (`422 QR_AMOUNT_MISMATCH`, `422 QR_REFERENCE_MISMATCH`). The QR merchant name is a display fact only: the registered name still comes from the hub and the name check is the standard one.

A `PROXY` creditor on `POST /api/v2/payment-orders` quotes `proxyLookupId`. Where the payment type has `payments.v2.payment-types.<type>.name-check: REQUIRED` (`SG_P2P` by default), the lookup must be a resolve-mode lookup of the order's party. The order stores the method, the masked proxy, the lookup id and the masked name; an account or bank code in the request is dropped. At `:submit-to-hub` the lookup must be confirmed and unexpired (`409 PAYMENT_STATE_CONFLICT` otherwise, nothing sent), and the hub receives its own lookup reference as `creditor.proxyLookupId`. Before it claims the order, `:submit-to-hub` asks the hub for the proxy again (outside any transaction, not counted in the party's lookup budget); if the masked name differs from the one the customer confirmed, or the proxy no longer resolves, it answers `409 PROXY_LOOKUP_MISMATCH` and sends nothing (#384). Two orders racing for one lookup: the second answers `422 PROXY_LOOKUP_MISMATCH` (#388). `GET /api/v2/payment-types` lists the profile's payment types with `available` (profile `active` flag and the operator kill switch); `payments-bff` reads it for the method list (#191). The outbox relay publishes `pay_outbox` in `seq` order (`horus.events.order-column`, #385).

```bash
curl -s -X POST localhost:8082/api/v1/proxy-lookups -H "Authorization: Bearer $TOKEN" -H 'Idempotency-Key: r1' \
  -H 'Content-Type: application/json' -d '{"partyId":"C-1001","method":"PAYNOW_MOBILE","value":"+6591234567"}'
# 201 {"lookupId":"pxl_01J...","method":"PAYNOW_MOBILE","proxyValue":"*******4567","payeeNameMasked":"TAN W** M***","onUs":false,...}
```


## PayNow registration (#295)

`POST /api/v1/proxy-registrations` links the customer's own mobile number or NRIC to one of their own active accounts through
`payment-hub-acl`. The customer comes from `X-Customer-Id` (on-behalf service token), never from the body. The one-time
`stepUpToken` is spent here at iam, once, and is not stored; only the masked proxy is stored and returned. `GET` lists the
customer's proxies, `DELETE /api/v1/proxy-registrations/{id}` removes one. Another customer's id answers the same `404` as an
unknown one. The service client `payments-svc` needs the scope `svc:customer.read` (added to the demo realm).

Sample, as Satish (C-1001) through the BFF: `POST /v1/payments/proxy-registrations` with
`{"proxyType":"MOBILE","proxyValue":"+6591234567","accountId":"100-200001-1","stepUpToken":"<from verify>"}`.

## Bank caps with four-eyes (#299)

The bank caps a payment type (and optionally a channel) in two steps. Operator one proposes a daily and a per-payment cap with `POST /api/v1/bank-limit-changes`. A different operator approves with `POST /api/v1/bank-limit-changes/{changeId}:approve` or refuses with `:reject`; both need `Idempotency-Key` and `If-Match` (the ETag from the proposal; a stale value gets 412). The same operator cannot decide their own change (422 `FOUR_EYES_REQUIRED`). Nothing applies until approval.

An approved cap is stored in `pay_bank_limit_cap` and read on the next limit reservation: it can only lower the limit the rule set gives. A reservation names its channel (`MOBILE` or `WEB`, set by the payment BFF from the sign-in client, never by the customer): the cap for that channel and the cap for `ALL` both apply and the stricter wins. A reservation without a channel fails closed: every cap of the payment type applies, the strictest channel cap as well as `ALL`. A cap or reservation for a channel that is not `ALL` or in `payments.limit-channels` (default `MOBILE,WEB`) is refused with 422. The daily counter is shared across channels, so a web payment uses up the mobile daily cap too. The reservation event carries the channel and the daily limit that applied. A payment over a limit is refused with `422 LIMIT_EXCEEDED`; `violations[0].code` says which kind refused: `PER_PAYMENT_LIMIT_EXCEEDED` or `DAILY_LIMIT_EXCEEDED`. When both refuse, the one that leaves less is named. `GET /api/v1/limit-counters?...&channel=WEB` returns `limits` with the caps and the customer's own limit that apply on that channel, so the caller can work out what can really be sent (#628). The customer may be told the payment limit that refused and what can still be sent (D-145). `GET /api/v1/bank-limit-caps` lists the caps in force.

`GET /api/v1/limit-counters` names the customer in its query (`partyId`). The Tomcat access log is off by default; if you switch it on, keep `server.tomcat.accesslog.pattern` as shipped, which logs the path and never the query. A proxy or tracing agent put in front of this service must drop the query too.

Every proposal, approval and rejection writes an append-only row in `pay_control_audit` (kind `BANK_LIMIT_CAP`, both users named) and emits `payments.control.limit-cap-{proposed,approved,rejected}.v1`. Until the back office (M5), operators use the API with two operator tokens (scopes `svc:payments.write` and `svc:payments.read`, distinct `sub`).

## Payments held for a check (#674, D-146)

- **One end per hold.** When an order moves to `PENDING_REVIEW`, payments stores when the hold began and when it ends in `pay_held_payment`, by the database clock and `HELD_PAYMENT_EXPIRY_HOURS`, in the same transaction. A payment held before this release has no row; its end counts from the order's last change.
- **Who reads it.** `GET /api/v2/payment-orders/{paymentId}` returns `holdEndsAt` while the order is held, only to a caller with `svc:payments.read`. No other caller gets it, `payments:read` included. payment-process uses it and keeps no figure of its own.
- **Ending a hold nobody decided.** payment-process sends `:block` with `onlyIfHeld: true` once `holdEndsAt` has passed. payments blocks the order only if it is still `PENDING_REVIEW` and its end has been reached by the database clock, otherwise `409 PAYMENT_STATE_CONFLICT`, so a decision that came first stands and a call that comes early changes nothing. Without `onlyIfHeld` the same time rule holds for a `PENDING_REVIEW` order: before the end only two people refuse it, so `:block` answers `409` and changes nothing (#676). A `VALIDATED` order is blocked as before. From the end on the payment can no longer be let go. The customer reads the normal refusal.

## Decide a payment held for a check (#676, D-148, D-149)
Two people decide an order in `PENDING_REVIEW`. There is no screen yet; operators use the API.

| Call | Who | What it does |
| --- | --- | --- |
| `POST /api/v1/held-payment-decisions` | maker | Proposes `RELEASE` or `REFUSE` with a reason. One proposal waits per payment (`409` for a second) |
| `POST /api/v1/held-payment-decisions/{decisionId}:approve` | checker, not the proposer | `RELEASE` moves the order to `VALIDATED`, `REFUSE` to `BLOCKED`, in the same transaction |
| `POST /api/v1/held-payment-decisions/{decisionId}:reject` | checker, not the proposer | Turns the proposal down with a reason. The payment stays held and can be proposed again |
| `GET /api/v1/held-payment-decisions`, `GET .../{decisionId}` | maker or checker | Reads decisions, with `holdEndsAt`, the seconds left and `nameCheckEnded` (`true`: a release would be refused at submission, because the name check has ended) |

- **Access.** Scope `svc:payments.held-decisions` and the maker or checker role, both checked by the API. The person who pays cannot decide their own payment (`linked_customer_id`). A command needs an `Idempotency-Key`, a decision also `If-Match`.
- **Time.** The end is the stored one of the section above. A waiting proposal does not stop the clock. After the end nothing can be proposed or decided. A proposal still waiting when the order leaves the hold becomes `LAPSED`.
- **Two logins of one customer are one person.** The proposer's linked customer ids are stored; a checker who holds one of them gets `422 FOUR_EYES_REQUIRED`.
- **After a release.** An approved release ends the hold and the order is `VALIDATED` again; a service may still stop the payment afterwards with `:block`, which sends no money.
- **Let go only if somebody waits.** The caller of `:hold-for-review` sends `waitsForDecision: true` when it waits for the decision and sends the payment on; the current payment process does. Without it (an older process instance, another caller, a payment held before this release) the payment can only be refused (`409 HELD_PAYMENT_RELEASE_NOT_ALLOWED` for a release). The flag counts for one hold: `pay_held_payment.waited_from` equals `held_at` only when the caller of this hold sent it.
- **The old route.** `:clear-review` releases nothing: it answers `409 PAYMENT_STATE_CONFLICT`, records the calling client in the audit table and logs a warning. It is deprecated (sunset 2027-03-31). The approval uses the same internal step.
- **One winner.** An approval and the end of an undecided hold lock the same order and read the same stored end by the same clock: the approval counts only before it, the end only from it.
- **Record.** `pay_held_payment_audit` is append-only (triggers): who proposed, who decided, when, why and the outcome, and the refused attempts on an existing payment or decision: wrong role, same person, the person's own payment, missing `linked_customer_id` (person, step, code), each written in its own transaction so it outlives the rollback. A call without the scope is refused before the service and is not recorded. The payment trace shows who and the outcome, never the reason. Events: `payments.held-payment-decision.{proposed,approved,rejected,lapsed}.v1`, without the reason.

## Kill switch and operator block (#305, D-101)
- **Kill switch per payment type.** `POST /api/v1/kill-switch-changes` proposes switching a payment type off or back on (maker); `POST /api/v1/kill-switch-changes/{changeId}:approve` and `:reject` decide it (checker, never the proposer: `422 FOUR_EYES_REQUIRED`). `GET /api/v1/kill-switches` lists the state and `GET /api/v1/kill-switch-changes` the requests. A decision needs `If-Match` (the version, `412` when stale) and an `Idempotency-Key`.
- **One name per kind of payment (#650).** A payment type can have more than one name. `payments.kill-switch.aliases` maps each other name to the name orders are sent under (`SG_FAST` to `SG_FAST_ACCOUNT`, `BILL_PAYMENT` to `SG_BILL`, `OWN_TRANSFER` and `SG_INTERNAL_OWN` to `INTERNAL_TRANSFER`). A switch or block stored under any name of a type stops its orders. To remove a default alias, map the name to itself (`SG_FAST: SG_FAST`). These are not the limit names: an own transfer has its own limit but no switch of its own. `payments.kill-switch.not-sent` lists types no order uses: a switch or block on one, or on an unknown type, answers `422 PAYMENT_TYPE_UNKNOWN`, and a new v2 order of one answers `PAYMENT_TYPE_INACTIVE`. `GET /api/v1/kill-switches` also returns `paymentTypes`, the types a switch can be set on, which the back office offers.
- **Several stops on one type.** A second stop stands beside the first (`pay_kill_switch_earlier_stop`); `stops` lists them. A request to resume keeps the ids it lifts (`liftsChangeIds`) and is refused with `409 KILL_SWITCH_CHANGED` when the stops in force are others. What an approval removes is named in `replacedSwitches` on the audit row and the event.
- **What a stop does not reach.** The switch and the block are asked when a v2 order is created. An order already made is still sent: scheduled, waiting for a signature, or the first payment of a recurring plan. An order held for a check is the exception: payment-process asks the stops again before it goes on (#674). A direct debit collected by a biller makes no order here, and the v1 order endpoints do not ask.
- **Operator block per customer.** The block endpoints (`/api/v1/payment-blocks`, with `:approve` and `:lift`) and `GET /api/v1/payment-control-audits` are operator-only. Each block is lifted by itself; another one of the same customer stays in force. `orderPaymentType` on a block is the name its orders are sent under. `paymentType` is a closed list and is left out when it has no name for the type, so only a block with neither field covers every type.
- **Refusal.** While a type is off, a customer is frozen, or an effective block applies, a new order is refused at creation with `422` `PAYMENT_TYPE_SUSPENDED`, `DIGITAL_PAYMENTS_FROZEN` or `PAYMENT_BLOCKED` and a plain message; no order is stored. Orders already created or at the hub are not touched. If the control tables cannot be read the service fails closed: `503 PAYMENT_CONTROLS_UNAVAILABLE`, no order.
- **Operator session only.** The kill-switch endpoints need the scope `payments:operator` (a person's scope, not a `svc:` service scope); the block and audit endpoints keep their scopes and also accept it. The realm gives the scope to `payments-ops-maker` and `payments-ops-checker`, not to a viewer (#665). All need an operator token: no `customer_id` claim, `azp` in `payments.operator.clients`, the role `payments.operator.role` in `realm_access.roles`, a user subject (not a service account). Customer, exchanged and service tokens get `403`.
- **Audit.** Every proposal, approval, rejection and lift is a row in `pay_control_audit` with the actor; the table blocks UPDATE, DELETE and TRUNCATE.

| Variable | Default | Meaning |
|---|---|---|
| `PAYMENTS_OPERATOR_ROLE` | `payments-operator` | role an operator token must carry (`payments.operator.role`) |
| `PAYMENTS_OPERATOR_CLIENTS` | `payments-operator` | clients (`azp`) that count as operator sessions (`payments.operator.clients`) |

Keycloak (`deploy/keycloak/horus-bank-realm.json`) seeds the role, the client `payments-operator` and two operators, `op-maker` and `op-checker`. Passwords and the client secret come from the environment (`OPERATOR_MAKER_PASSWORD`, `OPERATOR_CHECKER_PASSWORD`, `PAYMENTS_OPERATOR_CLIENT_SECRET`); the realm file only holds demo defaults. Add `payments-operator` to `OIDC_ALLOWED_CLIENTS`.

## Customer-set lower limits (#300, D-104, D-108)

A customer sets their own daily limit per payment type. It comes on top of the rule set and the bank's ALL and channel caps and can only lower them: `reserveLimit` takes the lowest of the three, so Satish lowering his PayNow limit (`SG_P2P`) to SGD 200.00 means a SGD 250.00 payment is refused with the limit and what is left.

- `GET /api/v1/customer-limits` lists each offered type with `limit`, `bankMaximum` (the strictest bank cap over every channel), `used` today and a waiting `pendingLimit`.
- `POST /api/v1/customer-limits/{limitType}:set` applies a value at or below the limit in force at once; above the bank maximum it is `422 LIMIT_ABOVE_BANK_MAXIMUM`. A higher value is a raise: it needs a `stepUpToken` (spent once at iam with `CUSTOMER_LIMIT_RAISE`, never stored) and is held as `pendingLimit` until `pendingEffectiveAt` (the request plus the wait). Until then the lower limit holds; once the wait has elapsed by the database clock the next payment counts the new limit, and the apply job records it (audit `RAISE_APPLIED`).
- `POST /api/v1/customer-limits/{limitType}:cancel-raise` keeps the lower limit; no step-up.
- Every change writes `pay_customer_limit_audit` (append-only) and an outbox event `payments.customer-limit.<lowered|raise-requested|raise-applied|raise-cancelled>.v1` in one transaction. The notification flow turns the event into the customer's alert.
- The customer comes from `X-Customer-Id` (service token with `svc:on-behalf`), never from a body. Every table and query carries the tenant.

Known limits of this slice: where no bank cap exists for a type, payments does not know the rule-set limit, so a first value is accepted as a lowering (the lowest-of rule keeps it harmless). Blocking a raise during the new-device cooling-off (#302, D-104) is a follow-up and is not built here.

## Recall controls and scheduled payments (M3/M4 API gaps, D-122, D-139)

- **Recall step-up.** A recall request runs the payment step-up rule on the recalled payment: the type's `signature-required-from` floor, or the new-device cooling-off. When it applies and no valid token comes with the request the answer is `422 STEP_UP_REQUIRED`; a token iam refuses or one already used is `422 STEP_UP_INVALID`; iam down is `503 STEP_UP_UNAVAILABLE`. The token is spent at iam (binding paymentId, currency, amountMinor) and recorded once in `pay_step_up_use`. `GET /api/v1/payment-orders/{id}/receipt` returns `recallOptions` (allowed, reasonCode, message, stepUpRequired); send the session's device in `X-Device-Id` on the receipt and the create call.
- **Daily cap and one open case.** At most `payments.recall.max-per-day` cases per customer per business day; the check and the insert run under a transaction-scoped advisory lock, so parallel requests cannot pass the cap together. A payment with an open case answers that case. The alert, the audit row and the event are written in the same transaction as the case. `GET /api/v1/payment-recalls/reasons` lists the reasons for the form.
- **Step-up spent before the transaction (accepted trade-off).** The recall step-up token is spent at iam before `tx.inTransaction`, because no HTTP call may run inside a DB transaction or while the advisory cap lock is held. The unlocked cap pre-check runs first, so only two near-simultaneous requests of one customer can reach the locked check. The loser gets `422 RECALL_DAILY_LIMIT_REACHED` with wording that tells the customer to confirm again; no case is inserted and the token stays consumed once (the iam consume key is a digest of tenant, party, payment and idempotency key, so a same-key retry replays). Counter `recall.stepup.burned_on_cap_race` shows how often this happens; if it is common, move to a pending-step-up state with a second transaction. The iam client has a connect (2 s) and read (8 s) timeout.
- **Alerts** carry `entryReference` (the hub reference of the credit, the return, or the recalled payment). The recall-requested alert is stored and published (`payments.alert.raised.v1`, kind `RECALL_REQUESTED`) but is not in `GET /api/v1/payment-alerts`: a new value of that response enum is a breaking change for the contract check, so the list takes it when the architect decides how.
- **Scheduled one-offs.** `GET /api/v1/scheduled-payments?partyId=` lists the customer's own `SCHEDULED` orders that are not occurrences of a plan, soonest first, paged by `cursor`; `runsOn` is the day after the calendar shift (D-111).
- **Change the amount of a plan.** `POST /api/v1/standing-instructions/{id}:change-amount`: a lower amount needs no step-up and is audited as `AMOUNT_LOWERED`; a raise needs a token spent with `payments.step-up-rule.plan-amount-raise-action`; a change of payee, account, frequency or count is a new plan. Event `payments.standing-instruction.amount-changed.v1` with `previousAmountMinor`.
- Environment: no new variables. The payments client in the realm asks for the optional scope `svc:iam.read` (device facts) next to `svc:iam.step-up.consume` and `svc:on-behalf`.

## Returns, recalls, alerts and activity (#318 to #322, D-113 to D-118)

Flyway V40 adds `pay_order_return`, `pay_recall`, `pay_recall_audit` (append-only) and `pay_alert`. Contract: openapi 0.20.0, asyncapi 0.11.0 (V41 adds `pay_alert.entry_reference` and an index for the scheduled list).

- **Return** (#320). A hub return applies to the order only after it settles; an early one waits in `pay_order_return` and is applied when the order settles. Applied once per hub reference.
- **Recall** (#319). `POST /api/v1/payment-recalls` (customer, `Idempotency-Key`) for a settled payment inside `payments.recall.window-days` (30). An operator approves or rejects with the scope `svc:payments.recall-approve` (held by the `payments-operator` client only, for the realm roles `payments-ops-maker` and `payments-ops-checker`; `svc:payments.callback-ops` does not open recalls). Four eyes compares more than the token subject: the token must carry the claim named by `payments.recall.linked-customer-claim` (default `linked_customer_id`, the customer ids the same person holds, or `payments.recall.no-link-marker`, default `NONE`, for a person who is no customer). The decision is refused when the list holds the customer who asked (`422 FOUR_EYES_REQUIRED`) or when the token has no such claim (`403 FOUR_EYES_IDENTITY_UNKNOWN`). The realm adds the claim through the scope and seeds `NONE` for `op-maker` and `op-checker`; set the user attribute `linked_customer_id` for a staff member who also banks with us. Approval asks the hub once. Evidence is plain text of at most `payments.recall.max-evidence` characters (letters, digits, spaces and `. , ; : ! ? ' " ( ) - / & @ # % + _`); anything else is `422`. A hub answer that names a recall id applies to that case only. Events `payments.recall.*.v1`.

  Retry of an approved recall the hub has not taken (`payments.recall.send-retry.*`): a job takes due cases with `FOR UPDATE SKIP LOCKED` (`interval` PT30S, `grace` PT15S, `batch` 50), asks again with the case id as key, waits `backoff-base` (PT1M) doubling to `backoff-max` (PT30M) after each failure, and once the case is `max-age` (PT24H) since approval marks it stuck, once, and publishes `payments.recall.stuck.v1`; an operator can still call `:send`. `payments.recall.send-retry.enabled=false` turns the job off. `payments.recall.enabled` (profile `features.recalls`, default true) off answers a new request `422 RECALL_NOT_ALLOWED`; open cases are still decided, sent and drained.
  Recall is a service-owned case in `payments`, not a Process Engine instance in M4 ([ADR-0013](../../docs/adr/0013-recall-is-a-service-owned-case-in-payments.md), D-123). States: `REQUESTED`, `APPROVED`, `REJECTED`, `SENT`, `ACCEPTED`, `REFUSED`. The hub is called after the approval commit, with no transaction or row lock open, keyed by the recall id; a retry sweeper (`payments.recall.send-retry.*`: interval 30s, grace 15s, batch 50, max-age PT24H) re-sends `APPROVED` cases the hub has not accepted and raises `payments.recall.stuck.v1` past max-age (ADR-0013, TR-PAY-RCL-05). One hub that does not answer ends the sweep and the cases not yet called get their lease back; the hub connect plus read timeout must stay below `backoff-max` or the service does not start; the warn log carries the exception class only, never a hub response. The `recalls` feature switch (`features.recalls`, default on) refuses new requests with `422 RECALL_NOT_ALLOWED` and still drains open cases (TR-PAY-RCL-06). The move to the engine has stated conditions in ADR-0013 decision 8.

```mermaid
stateDiagram-v2
  direction LR
  [*] --> REQUESTED: customer asks
  REQUESTED --> APPROVED: operator approves
  REQUESTED --> REJECTED: operator rejects
  APPROVED --> SENT: hub accepted (inline or sweeper)
  APPROVED --> REFUSED: hub refused at intake
  SENT --> ACCEPTED: hub answer accepted
  SENT --> REFUSED: hub answer refused
```
- **Alerts** (#321). `GET /api/v1/payment-alerts`: money received, and returns, once per hub reference. Event `payments.alert.raised.v1`.
- **Activity and receipts** (#322, #318). `GET /api/v1/accounts/{accountId}/activity`, `.../activity/entry`, `GET /api/v1/payment-orders/{paymentId}/receipt`. History is read from core-acl on each call and never copied; a core that cannot answer is `503 CORE_UNAVAILABLE`. The payer note shows on the detail only.

| Property | Default | Meaning |
|---|---|---|
| `payments.recall.window-days` | 30 | days from settlement a recall may be asked for |
| `payments.recall.max-per-day` | 3 | recall cases one customer may open in a business-zone calendar day; a closed case still counts (D-139) |
| `payments.recall.step-up-action` | `RECALL_REQUEST` | iam action the recall step-up token is spent with; its binding is paymentId, currency, amountMinor |
| `payments.recall.reason-labels`, `.blocked-wording` | three labels; four sentences | what the customer reads for each reason and for each reason a recall is not allowed |
| `payments.recall.send-retry.max-age` | PT24H | time since approval after which an unsent case is stalled (replaces `max-attempts`) |
| `payments.step-up-rule.cooling-off-enabled`, `.cooling-off-hours` | false, 12 | new-device cooling-off for the recall step-up rule; reads iam device facts (scope `svc:iam.read`) |
| `payments.step-up-rule.plan-amount-raise-action` | `STANDING_INSTRUCTION_AMOUNT_RAISE` | iam action a raise of a repeating payment is spent with |
| `payments.recall.allowed-kinds`, `.reasons`, `.max-evidence` | account and proxy; MISTAKE, WRONG_AMOUNT, OTHER; 105 | what may be recalled, reason codes sent to the hub, evidence length |
| `payments.activity.page-size`, `.max-page-size`, `.lookback-months`, `.in-progress` | 20, 50, 12, 5 | activity paging and look-back |
| `payments.alerts.*` | see `M4Properties` | alert titles and return wording; never mentions scam, fraud or risk |

Sample (customer token with `svc:payments.customer.read` and `X-Customer-Id`):

```bash
curl -s -H "Authorization: Bearer $TOKEN" -H "X-Customer-Id: C-1001" localhost:8082/api/v1/accounts/100-200001-1/activity
```

## Payments operations: repair, trace and reconciliation (#328 to #330, D-124 to D-130)

Back-office APIs for signed-in operators; a customer or service token never opens them. A person needs an operator session (the `payments-operator` client, no `customer_id`) and a **realm role**; the token must also carry the matching **scope**, and the service checks both.

| Role (realm) | Scopes | May |
| --- | --- | --- |
| `payments-ops-maker` | `svc:payments.ops.read`, `svc:payments.ops.make` | claim a case (a 15-minute lease), check the hub, prepare one action, open a money case, run a match |
| `payments-ops-checker` | `svc:payments.ops.read`, `svc:payments.ops.check` | approve or reject what another person prepared, clear a lapsed lease, export unmasked evidence with a reason; cannot claim |
| `payments-ops-viewer` | `svc:payments.ops.read` | search, read a trace and the match, export masked evidence with a reason |

Maker and checker also get `svc:payments.held-decisions`; there the service checks the maker or checker role itself. They also get `payments:operator`, `svc:payments.callback-ops` and `svc:payments.recall-approve` (limits, switches, blocks, call-back holds, recalls). For these three the service checks the scope and `payments.operator.role`, which a viewer has too, so the realm mapping is what keeps a viewer out (#665). The role itself is mapped on the client `payments-operator`; without that mapping no operator token carries it and every call answers `403`.

The demo realm seeds `aisha` (maker), `daniel` (checker) and `mei` (viewer) beside `op-maker` and `op-checker`; passwords come from `OPERATOR_AISHA_PASSWORD`, `OPERATOR_DANIEL_PASSWORD` and `OPERATOR_MEI_PASSWORD` (demo defaults only in the realm file).

- **Repair** (`/api/v1/repair-cases`). An order that becomes `UNKNOWN` opens a case by itself; the process may open other kinds (`POST`, scope `svc:payments.write`). Verbs: `:claim`, `:release-lease`, `:check-hub`, `:prepare`, `:approve`, `:reject`. The hub is the evidence of record (D-126): the maker cannot type "settled"; `RESOLVE_SETTLED` needs the stored hub answer `ACSC` with a reference, `RESOLVE_FAILED` the hub refusal, `RELEASE` the hub's "no such order". The approver must differ from the preparer (`422 FOUR_EYES_REQUIRED`, enforced in the service and by a table check). An answer older than `payments.ops.repair.evidence-max-age` is fetched again at approval. Nothing is ever resubmitted: the repair service holds a status-only port. The audit row (both people) and the outbox event are written in the same transaction as the change; hub calls run outside any transaction. When a repair resolves the order (settled, failed or released) the customer gets an alert (`REPAIR_RESOLVED`, pushed by `payments.alert.raised.v1`; kept off the customer's alert list of contract 0.21.0) in the same transaction. The queue is oldest first; each case carries `ageing` (age, due time, `breached`) from `payments.ops.sla`.
- **Trace** (`/api/v1/ops/payments`, `/{id}/trace`, `/{id}:export-evidence`). Search by party, reference, amount, dates and status, newest first, with an opaque cursor. The trace joins process steps, rule decisions (rule set and version, reported by the process at `POST /api/v1/payment-orders/{id}/rule-decisions`, since payments cannot call upward, D-022), hub steps and the audit trails. Names are masked; an export needs a reason and is audited with the person, the role and a SHA-256 fingerprint; unmasked needs a checker and the check scope, and its body is never kept in the idempotency table (a repeat builds it again and is audited again) (D-128).
- **Reconciliation** (`/api/v1/ops/match-runs`, `/api/v1/ops/match-items/{id}:open-repair|:open-money-case`, `/api/v1/money-cases`). A run reads the hub's whole order report (`payment-hub-acl` 1.3.0) outside any transaction, then compares by end-to-end id. It changes no order; a mismatch becomes work only when a maker takes it into repair, and an order only the hub holds becomes a money case owned by Payments Operations (D-127). A line both sides hold matches only when status class, currency and amount agree (`AMOUNT_DIFF` otherwise). The control totals tie our side to the hub's declared totals per status class and currency (`totalsDifference`, signed); `differenceExplained` says the lines that did not match account for the whole difference and the hub's own lines carry its totals; `settledAgrees` is the settled class alone. The tie to the hub's settlement statement is not in the order report and is not computed here. A partial report ends the run (`503 HUB_REPORT_INCOMPLETE`). One run per tenant, day, report `lastChangeAt` and our side of the day: a later change at the hub, or a repair applied on our side, is a new revision. On a day the hub closed provisionally (`CLOSED_PROVISIONAL`) a later revision marks the lines that are new (`LATE_ITEM`) or changed class (`RETURNED_AFTER_CLOSE`, `CHANGED_AFTER_CLOSE`); such a line is a mismatch until our order follows. Starting a run and raising a money case are audited (`pay_recon_audit`).
- **Events** (topic `payments.events.v1`): `payments.repair.opened|prepared|approved|rejected.v1`, `payments.money-case.raised.v1`, `payments.match.completed.v1`.
- **Configuration** (`payments.ops.*`, every value has a default and a validation): `roles.*` realm role names, `repair.lease` (15 minutes) and `repair.tenant-leases`, `repair.evidence-max-age` (1 hour), `repair.flag-after-rejections` (2), `repair.kinds`, `repair.failed-reasons`, `search.*` page sizes, `evidence.min-reason` and `max-reason`, `match.ours-only-grace` (5 minutes), `match.page-size`, `match.max-lines`, `sla.repair-by-kind` and `sla.repair-default` (late after 4 hours for an UNKNOWN order, 8 for the rest), `repair.lease-min` and `lease-max` (a lease outside them fails startup), `match.hub-only-raises-security` (the business day of a run is `payments.business-zone`, the tenant profile's zone, Asia/Singapore for the demo tenant), `money-case.owner`, `money-case.finance-involved`, `money-case.due`.
- **Demo path.** The seed `db/seed/R__demo_seed.sql` (demo only; compose sets `SPRING_FLYWAY_LOCATIONS=classpath:db/migration,classpath:db/seed`) holds an `UNKNOWN` order of SGD 250.00 with its case, two rule decisions and a match run that shows the hub-settled, ours-unknown mismatch, a hub-only order and an order we sent that the hub does not list (the run does not tie, and the lines explain the difference), and yesterday's provisional close with a late return (revision 2, `RETURNED_AFTER_CLOSE`). The seeded orders hold their limit reservations: S$370.00 of today's FAST limit of C-1001 is used on a fresh stack, in the counter as on the screen (#636). Sign in as `aisha`, claim `rpr_01JD0000000000000000SEED01`, check the hub, prepare "settled"; sign in as `daniel` and approve. `OpsApiTest.theDemoSeedHolds...` runs this path.

## Overseas payments: firm FX quote, corridors and tracking (#333 to #336, D-131 to D-138)

- `POST /api/v2/fx-quotes` asks the hub for a firm rate. The quote is bound to the tenant, the customer in the token (a `partyId` in the body or query is
  not read), the debit account, the amount and the service level, and is used by one order. It is kept in `pay_fx_quote` (V42) so the order is checked
  without calling the hub. The hold is per route in the corridor profile (D-133): `quoteValidity` PT60S for PayNow and PT120S for SWIFT, never above
  `payments.overseas.quote-validity-ceiling` (PT3M); a hub expiry beyond the route's hold is cut back to it. The open-quote ceiling is checked and stored
  under a lock on the customer, so quotes asked at once cannot pass it. A quote that has run out before submit ends the order FAILED with
  `FX_QUOTE_EXPIRED` and releases the limit; nothing goes to the hub.
- `GET /api/v2/overseas/corridors` lists the countries, currencies, purposes and one-payment caps the tenant allows. The PayNow cap is read on the
  converted amount in the debit currency. Each corridor carries its own purpose list (D-131).
- `GET /api/v2/payment-orders/{paymentId}/tracking` shows the steps Sent, In progress, At another bank, Credited (V43) for the signed-in customer. Steps
  only move forward. A hub word the service does not know shows as In progress and is never stored. An order past its resolution time shows Sent with
  the notice "We are looking into it" while the order is sent to repair. SWIFT is due five working days after it was sent, counted on the bank calendar
  (`payments.scheduling`) in `payments.business-zone`, not five days on the clock; PayNow is due after `PT60M`.
- A SWIFT beneficiary is sealed at rest with the same AES-256-GCM key as a bill reference (`PAYMENTS_BILL_REFERENCE_KEY`): name, address, account number
  and IBAN are stored sealed and dropped when the order ends. Replies show the name by the first letter of each word and the account number by its last
  four characters, and never the address. A US beneficiary needs an ABA routing number (nine digits, checksum) and an Indian one an IFSC, each in
  `bank.localClearingCode`, as the corridor's `beneficiaryFields` say (`BANK_ABA`, `BANK_IFSC`). `creditor.creditAmount.amountMinor` must be a whole number.
- Corridors, caps, purposes, quote holds and the fee table (with the date each row starts) are the tenant's profile (`profiles/bank-a/profile.yaml`
  `corridors`), mirrored in `payments.overseas` of `application.yml`. The fees there and in the hub simulator (SWIFT OUR 35.00, SHA 15.00, BEN 0.00;
  PayNow 0.50) are DEMO PLACEHOLDERS marked `demo: true`: not a price list, not real fees. The service does not show a hub quote whose fee is not the
  row in force, so the bank's table and the hub's profile cannot drift apart unseen. The real levels are the product owner's decision (D-134).
- Environment: `PAYMENTS_OVERSEAS_MAX_OPEN_QUOTES` (open quotes per customer), `PAYMENTS_OVERSEAS_SWEEP_ENABLED` (default true) and
  `PAYMENTS_OVERSEAS_SWEEP_INTERVAL` (how often overdue orders are looked at). With no corridor set the service offers no overseas route.
- Demo: `tools/demo-m6.sh` (rate for USD 1,000 by SWIFT, a PayNow rate to an Indian mobile number, a refusal over the cap).

## Creditor-binding keys: mount and rotation (#338, ADR-0014)

`payments` and `payment-process` read the same properties file (`PAYMENTS_CREDITOR_KEYS_FILE`, `PROCESS_CREDITOR_KEYS_FILE`). The BFF never does.

- **Compose (dev and demo only).** `make demo` runs `tools/gen-dev-creditor-keys.sh`, which writes `deploy/compose/keys/creditor-keys.properties` (git-ignored, labelled as dev keys) and compose mounts the directory read-only at `/run/horus/keys` in both services. `tools/gen-dev-creditor-keys.sh --rotate` adds a key version. These keys are not for any bank environment.
- **Kubernetes.** Create one Secret per environment from the bank's secret store, never from a file in this repository: `kubectl create secret generic creditor-binding-keys --from-file=creditor-keys.properties=<file>`. Mount it read-only at `/run/horus/keys` in both pods (volume `secret.secretName`, `defaultMode: 0440`, `fsGroup` of the service user), set the file variable to `/run/horus/keys/creditor-keys.properties`, and mount the directory, not a `subPath`: a `subPath` mount never sees an update. No key material goes in chart values; values name only the Secret. Only the `payments` and `payment-process` service accounts may read it. This repository holds no Helm chart for either service yet, so the chart change waits for the chart.
- **Rotation.**
  1. Add the new version to the secret store: a new `key.<tenant>.<kid>` line and `active.<tenant>=<newKid>`. Keep every earlier `key.` line.
  2. Update the Secret. Both services read the file again on change, so no restart is needed. A Kubernetes Secret volume updates within about a minute.
  3. Check that the file changed in both pods: `kubectl exec <pod> -- ls -l --time-style=full-iso /run/horus/keys/` shows a new modification time. The services reload on modification time only (security finding F1), so a rewrite that keeps the same time is missed; if in doubt, change the file twice at least one second apart or restart the pods.
  4. Check that a new overseas order carries the new kid in its digest (`OVERSEAS1:<kid>:...`; read it in a test tenant, never log it).
  5. Retire the old key only when no order in `PENDING_AUTH` holds its kid, and not before the longest `PENDING_AUTH` life plus the step-up token life has passed. Then remove its `key.` line the same way. A key removed early makes those orders answer 503 at sign.
- **Deploy order.** `payments` 0.24.0 and `payment-process` 0.12.0 roll out together (the realm gains `svc:payments.trace-write` for `payment-process-svc` first).

- **Direct-debit alerts** (#313, #314). When the hub advises a collection (taken or refused), and when the organisation, the bank or a lapse ends a mandate, payments stores an alert (kinds `MANDATE_DEBIT`, `MANDATE_ENDED`) and publishes `payments.alert.raised.v1` in the same transaction as the advice or the change, like the recall alert. Both kinds are kept off `GET /api/v1/payment-alerts` (a new enum value there is a breaking change). Wording: `payments.alerts.debit-taken-*`, `debit-refused-*`, `mandate-ended-*`. The mandate routes (`/api/v1/mandates`) take a customer scope, or the service scope together with `svc:on-behalf`, as the recall routes do.
