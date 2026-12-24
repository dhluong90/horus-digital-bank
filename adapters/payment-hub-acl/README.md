# payment-hub-acl

Anti-corruption layer to the bank's payment hub (ADR-0008, D-079). It serves `libs/adapter-sdk/api/payment-hub-acl.yaml` to `payments` and publishes the hub's statuses on `payment-hub-acl.events.v1` (contract `libs/adapter-sdk/api/events/payment-hub-acl.yaml`). Port 8092. Own database `payment_hub`, schema `payment_hub`.

The backend is chosen by the bank profile (`acl.paymentHub.backend`). The only backend today is `simulated`: a test hub in memory, one per tenant, with a control API (`api/simulator-control.yaml`) that scripts the hard cases of the payment flow design 7.8. A restart resets the test hub.

## How it behaves

- **Submit.** The ACL writes the submission with its `validUntil` to `pha_submission` and the message log, commits, and then calls the hub outside any transaction.
  - It never forwards after `validUntil`: it checks it again immediately before the call.
  - A `504` leaves the submission `UNCONFIRMED`, and a call with the same key asks the hub before anything else. It never resends.
  - A `503` means nothing was sent, so the same key may be retried.
- **Statuses.** Every status the ACL learns becomes one event: the acknowledgement, a push, a poll and the query of a reconciliation all go through the inbox `pha_inbox` on the hub's message id. The same status learned twice under different ids becomes one event. Statuses are relayed in the order they arrive, never ranked; `payments` ranks them. The recorded last status never leaves a final status, except that `RETURNED` follows `ACSC`.
- **Not found.** `NOT_FOUND` is final only after `validUntil` plus the clock-skew grace, and only when nothing was forwarded or the hub honours `validUntil` (capability 4). A final "not found" moves the submission to `NOT_RECEIVED`, which the poller no longer visits. With no record at all (`submissionSeen: false`) the answer is `final: false` and `payments` judges finality from its own `validUntil`.
- **Hold.** When the submission names a channel hold, the acknowledgement says `holdConsumedByHub`: false means `payments` releases the hold once the hub accepts the order (capability 6a).
- **PayNow proxies.** `payments` registers, lists and removes a customer's own MOBILE, NRIC or UEN on `/hub/v1/proxy-registrations` (idempotent, scope `write` to change, `read` to list). The ACL keeps no directory; the hub does. The simulated hub keeps one live directory per tenant: it starts from the seed (mobile `+6591112222` and `+6598765432`, UEN `201912345K`, NRIC `S1234567D`, all at other banks), a registration makes `lookupProxy` resolve the proxy to this bank (`own-bank-code`, default `HORUSSGSG`) with the holder's masked name, and a removal makes it `404` again. A proxy held here answers `422 PROXY_ALREADY_REGISTERED`, one held at another bank `422 PROXY_REGISTERED_AT_OTHER_BANK`, and a removal by another customer `422 PROXY_NOT_OWNED`. The control call `PUT /hub/v1/simulator/proxies` renames an entry so the next lookup disagrees with an earlier one; `:reset` restores the seed. Like every simulator control call, it exists only with the `simulator` Spring profile and `control-enabled` on (the simulator guard refuses to start otherwise). Every seeded proxy, NRIC `S1234567D` included, is synthetic.
- **Registered name.** A proxy lookup answers `registeredName` next to `maskedName`: the full account name, for the bank's server side only (payments keeps it to screen the payee and never shows it). Seeded entries carry `registered-name` in `acl.payment-hub.simulated.proxies`, a registration keeps the holder's name, and `PUT /hub/v1/simulator/proxies` takes an optional `registeredName`. Additive: a hub that returns none leaves the payee unscreenable and the payment is rejected, failing closed.
- **Inbound credits (#275).** `POST /hub/v1/simulator/credits` with `{"accountId":"100-200001-1","amount":{"currency":"SGD","amountMinor":5000},"counterpartyNameMasked":"T** W** M***","serviceLevel":"INSTANT"}` makes the simulated hub announce SGD 50.00 into Satish's account, as the hub's camt.054 does: one `payment-hub.credit.received.v1` event keyed `tenantId:accountId`, no payment order. It answers `202` with the `hubMessageId`; send the same `hubMessageId` again and the ACL keeps one event. With the core link on, the account is credited in the core first, once, keyed by `CR-<hubMessageId>`. `:reset` forgets nothing here: a credit is not simulator state.
- **Order report, FX quotes and tracking (#351, #352, #353).** `GET /hub/v1/order-reports` pages one snapshot of the hub's orders for a business date (cap 2 snapshots per tenant and date, lifetime `acl.payment-hub.report-snapshot-lifetime`, default 15 minutes). `POST /hub/v1/fx-quotes` gives a firm quote (default 60 seconds); a quote is single use and bound to the customer, debit account, amount and service level; an overseas order must name one (`422 FX_QUOTE_REQUIRED`), and one the hub does not know, has let lapse, already gave to another order or took for another customer, account or amount is `422 FX_QUOTE_UNKNOWN`, `FX_QUOTE_EXPIRED`, `FX_QUOTE_USED` or `FX_QUOTE_MISMATCH`. The corridor cap is checked again on the order. A settled `SWIFT` order is tracked in three steps, each one `payment-hub.payment.tracked.v1`. Control calls: `POST /hub/v1/simulator/orders` puts in the hub an order the ACL never forwarded; `POST /hub/v1/simulator/clock:advance` with `{"durationSeconds":86400}` moves the hub's and the core's clock and runs the steps that fell due (the clock is the service's, not the tenant's, and never goes back). Rates, fees (placeholders, not a price list), quote life per route (60 s PayNow, 120 s bank transfer, 180 s at most), the corridor caps and the steps are `acl.payment-hub.simulated.fx` and `.tracking`; the steps a customer may see are `acl.payment-hub.tracking-visible-steps` (an allowlist, default SENT, AT_INTERMEDIARY, CREDITED), and any other hub step is shown as `acl.payment-hub.tracking-neutral-step` (default IN_PROGRESS). Seeds for the overseas proxies: VPA `demo.payee@exampleupi` (India), `FOREIGN_MOBILE` `+60123456789` (Malaysia) and `+66812345678` (Thailand), all synthetic. Design: [`fx-quote-and-tracking-contract-design.md`](../../docs/architecture/fx-quote-and-tracking-contract-design.md).
- **Lookup fault scenes (#371).** `PUT /hub/v1/simulator/lookup-fault` with `{"fault":"TIMEOUT"}`, `UNAVAILABLE` or `RATE_LIMITED` makes every `lookupProxy` answer `504 HUB_TIMEOUT`, `503 HUB_UNAVAILABLE` or `429 PROXY_LOOKUP_RATE_LIMITED`; `NONE` (or `:reset`) restores normal answers. Submissions are not affected.
- **GIRO direct debits (#313, #314).** `/hub/v1/mandates` lists and reads a customer's mandates and approves, rejects, changes the limit of and cancels them (scope `write`); the bank calls `POST /hub/v1/mandates:apply-account-state` with its own scope `svc:payment-hub-acl.account-state` to suspend, resume or cancel the mandates of a frozen, restored or closed account (`stateVersion` is required; the bank maps its DORMANT and BLOCKED states to RESTRICTED and FROZEN; a mandate approved on a frozen account starts suspended; `stateVersion` keeps a late call from undoing a later one; more than 50 mandates to change is refused whole). Another customer's mandate is `404`. A limit raise needs `stepUpReference`. The simulator control API raises a request, cancels as the biller and collects a debit; a request nobody answers lapses to EXPIRED.
- **One set of books with the simulated core (#348).** With `ACL_SIMULATOR_CORE_LINK_ENABLED=true` the simulated hub works on the simulated core's balance through `core-acl`'s control API. It never shares a database with `core-acl` and never calls the `/core/v1` product contract.
  - On submit it reads the debtor's available balance (balance less holds and liens) and refuses with `AM04` (`INSUFFICIENT_FUNDS`) when it is short, or `AC06` when the account blocks debits; this is pattern A of D-080. A submission that names a `holdReference` is covered by the channel hold and is not checked again.
  - A payment that reaches `ACSC` is debited once, keyed by its hub reference, and consumes the channel hold if the hub consumes holds. A return is credited once, keyed by its return reference.
  - A transfer to an account at this bank (creditor `kind` `ACCOUNT` with no `bankCode` or `HORUSSGSG`, such as an own transfer from Everyday to Savings) is a book transfer (#591). On submit the hub refuses it with `AC01` when the core does not know the creditor account. At `ACSC` it books both legs under the hub reference: the debit on the debtor's account and the same amount as a credit on the creditor's. A return reverses both legs under the return reference.
  - A bill whose biller is settled at this bank (the bank's own card and loan, SP Services) is the same book transfer: the credit lands on the biller's collection account in the core, not on the card or loan itself. Passing the repayment on to the card or loan is the processor's work (#622).
  - A PayNow payment whose proxy lookup resolved to a registration at this bank is the same book transfer (#602). The hub keeps the account behind each lookup id it hands out, so the payment credits the account the payer confirmed.
  - On submit a book transfer is refused with `AC01` (`CREDITOR_ACCOUNT_INVALID`) when the creditor account is the debtor's own or no account stands behind an on-us proxy, and with `AG01` (`TRANSACTION_FORBIDDEN`) when the creditor account is in another currency than the payment.
  - A book transfer reaches `ACSC` only after both legs are booked. If a leg still fails after the last of five attempts, the order stays at its last status and is never settled: the bank's status checks mark the payment `UNKNOWN` and open a case in the repair queue. `GET /hub/v1/simulator` counts such orders as `unbooked=`.
  - Bookings run outside the hub's lock and are retried like pushes. The core books each reference once per direction (one debit leg and one credit leg), so a retry never moves money twice. If the core cannot be reached on submit, the hub answers `503` instead of sending unchecked money.
  - This setting is for the simulator only. No bank profile sets it, and it is off by default.
- **Polling.** Each open order has a `next_poll_at`. Every `ACL_PAYMENT_HUB_POLL_INTERVAL` the poller claims up to `ACL_PAYMENT_HUB_POLL_BATCH` due orders with `FOR UPDATE SKIP LOCKED`, the earliest due order of every tenant first, moves their next poll and commits before it calls the hub. An order of a poll-only hub that learns nothing waits twice as long each time, up to `ACL_PAYMENT_HUB_POLL_MAX_INTERVAL`, so stuck orders never keep newer ones waiting. An order of a hub that pushes is polled only every `ACL_PAYMENT_HUB_PUSH_RECHECK`, as a safety net for a lost push.

## Run locally

`make demo` from the repository root, then `tools/demo-acl.sh`. To run the service alone: `mvn -pl adapters/payment-hub-acl spring-boot:run`, with PostgreSQL, Kafka and Keycloak reachable.

## Environment

| Variable | Default | Meaning |
|---|---|---|
| `PORT` | 8092 | HTTP port |
| `DB_URL`, `DB_USER`, `DB_PASSWORD` | local `payment_hub` database | PostgreSQL connection |
| `KAFKA_BOOTSTRAP` | localhost:9092 | Kafka for the outbox relay |
| `OIDC_ISSUER`, `OIDC_JWKS_URI` | empty | Keycloak realm `horus-bank` |
| `OIDC_AUDIENCE` | payment-hub-acl | required token audience |
| `OIDC_ALLOWED_CLIENTS` | payments-svc,acl-demo | clients (`azp`) that may call |
| `ACL_PAYMENT_HUB_BACKEND` | simulated | the hub backend |
| `ACL_PAYMENT_HUB_VALID_UNTIL_GRACE` | 60s | clock-skew grace before `NOT_FOUND` can be final |
| `ACL_PAYMENT_HUB_POLL_INTERVAL` | 2s | poller round, and the first wait before an order of a poll-only hub is polled |
| `ACL_PAYMENT_HUB_POLL_MAX_INTERVAL` | 5m | longest backoff between two polls of one order |
| `ACL_PAYMENT_HUB_PUSH_RECHECK` | 10m | safety-net poll of one order when the hub pushes statuses |
| `ACL_PAYMENT_HUB_POLL_BATCH` | 100 | orders polled per round, shared fairly across tenants |
| `ACL_SIMULATOR_CONTROL_ENABLED` | false | expose `/hub/v1/simulator` (demo and tests only) |
| `ACL_SIMULATOR_STEP_DELAY`, `ACL_SIMULATOR_LATE_DELAY` | 500ms, 30s | simulated hub timing |
| `ACL_SIMULATOR_MANDATES_BANK_MAX_LIFETIME` | P7D | the bank's longest wait for a direct-debit request (`giro.eddaRequestMaxDays` of the bank profile, D-121); a request lapses at the lesser of the organisation's expiry and this |
| `ACL_SIMULATOR_MANDATES_ORGANISATION_TTL` | P7D | the organisation's own expiry when a simulator call gives none |
| `ACL_SIMULATOR_CORE_LINK_ENABLED` | false | share one balance with the simulated core (demo and tests only) |
| `ACL_SIMULATOR_CORE_LINK_BASE_URL` | http://localhost:8091 | `core-acl` base URL for the link |
| `ACL_SIMULATOR_CORE_LINK_TIMEOUT` | 2s | connect and read timeout of each link call |
| `ACL_SIMULATOR_CORE_LINK_TOKEN_URI` | empty | token endpoint for the link's service token; empty sends no token |
| `ACL_SIMULATOR_CORE_LINK_CLIENT_ID` | acl-demo | service client; needs `svc:core-acl.simulate` (and `svc:on-behalf` with `allowed_tenants` for more than one tenant) |
| `ACL_SIMULATOR_CORE_LINK_CLIENT_SECRET` | empty | its secret; set it only in the environment |
| `EVENTS_RELAY_ENABLED` | true | turn off only in tests |

The `simulated` hub's defaults (status push, honours `validUntil`, consumes holds), its PayNow proxy directory and its time zone are in `acl.payment-hub.simulated.*` in `application.yml`.

**Simulator switches refuse to start outside a simulator run.** `ACL_SIMULATOR_CONTROL_ENABLED` or `ACL_SIMULATOR_CORE_LINK_ENABLED` may be `true` only when the backend is `simulated` **and** the Spring profile `simulator` is active (`SPRING_PROFILES_ACTIVE=simulator`). Otherwise the service fails at startup with a message naming the switch (`SimulatorGuard`). The control API controller and the core link also carry `@Profile("simulator")`. `deploy/compose.yml` sets the profile for the laptop demo and turns the core link on for this service only, with the realm client `payment-hub-acl-link` (scope `svc:core-acl.simulate` only; its secret is `ACL_LINK_CLIENT_SECRET`, demo default in compose); no bank deploy should. `tools/demo-acl.sh` step 6 shows a settled payment and its return in the balance `core-acl` reports.

Scopes: `svc:payment-hub-acl.read`, `svc:payment-hub-acl.write` (contract), `svc:payment-hub-acl.simulate` (control API).

## Sample requests

```bash
TOKEN=$(curl -s -d grant_type=client_credentials -d client_id=acl-demo -d client_secret=horus-acl-demo \
  http://localhost:8180/realms/horus-bank/protocol/openid-connect/token | jq -r .access_token)
# Script a reject, then submit
curl -s -H "Authorization: Bearer $TOKEN" -H 'Content-Type: application/json' \
  -d '{"endToEndId":"E2EDEMO1","scenario":"REJECT_AT_SUBMIT","isoReasonCode":"AM04"}' http://localhost:8092/hub/v1/simulator/scripts
curl -s -H "Authorization: Bearer $TOKEN" -H 'Content-Type: application/json' -H 'Idempotency-Key: pmt_DEMO1' \
  -d '{"paymentId":"pmt_DEMO1","endToEndId":"E2EDEMO1","uetr":"7c9e6679-7425-40de-944b-e07fc1f90ae7","serviceLevel":"INSTANT",
       "amount":{"currency":"SGD","amountMinor":12500},"validUntil":"2099-01-01T00:00:00Z",
       "debtor":{"accountId":"100-200001-1","name":"Satish Kumar"},
       "creditor":{"kind":"ACCOUNT","accountId":"200-100777-3","bankCode":"DBSSSGSG","name":"Tan Mei Ling"}}' \
  http://localhost:8092/hub/v1/payment-orders
curl -s -H "Authorization: Bearer $TOKEN" http://localhost:8092/hub/v1/payment-orders/E2EDEMO1
# Register Satish's mobile, look it up, then rename a seeded entry for the name-mismatch case
curl -s -H "Authorization: Bearer $TOKEN" -H 'Content-Type: application/json' -H 'Idempotency-Key: reg-demo-1' \
  -d '{"proxyType":"MOBILE","proxyValue":"+6591234567","customerId":"C-1001","accountId":"100-200001-1","accountHolderName":"Satish Kumar"}' \
  http://localhost:8092/hub/v1/proxy-registrations
curl -s -H "Authorization: Bearer $TOKEN" -H 'Content-Type: application/json' \
  -d '{"proxyType":"MOBILE","proxyValue":"+6591234567"}' http://localhost:8092/hub/v1/proxy-lookups
curl -s -X PUT -H "Authorization: Bearer $TOKEN" -H 'Content-Type: application/json' \
  -d '{"proxyType":"MOBILE","proxyValue":"+6591112222","maskedName":"T** W** L***"}' http://localhost:8092/hub/v1/simulator/proxies
# With the core link on (ACL_SIMULATOR_CORE_LINK_ENABLED=true, ..._TOKEN_URI and ..._CLIENT_SECRET set), a payment above
# Satish's available SGD 5,000.00 is refused with 422 INSUFFICIENT_FUNDS / AM04 without any script, and a settled
# payment lowers the balance core-acl shows at GET /core/v1/accounts/100-200001-1.
```
