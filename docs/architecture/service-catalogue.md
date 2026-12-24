# Service catalogue

_Status: accepted by the product owner, 27 Nov 2026 (D-049 to D-051, [ADR-0005](../adr/0005-service-catalogue.md)). This page is the one list of deployable services; the table in [overview.md](overview.md) section 6 points here. API and event rules: [api-design-principles.md](api-design-principles.md) and [ADR-0006](../adr/0006-api-design-and-contract-testing.md). Amended on 8 Dec 2026 by [ADR-0008](../adr/0008-channel-stops-at-payment-hub.md) (D-076, D-077): `payment-hub-acl` replaces `rail-fast`. The bank boundary services are named ACLs, with the simulated bank as an ACL backend (D-079). Amended on 9 Dec 2026 by D-080 (`ledger` leaves the digital bank; `payments` keeps a thin register and calls `core-acl`), D-081 (stand-in is the bank's), and D-082 and D-083 ([payment flow design](payment-flow-design.md): sync up to the hub's acknowledgement, events after it, `validUntil` on every submission)._

## 1. The count

| Stage | New services | Running services | Names |
|---|---:|---:|---|
| POC | 6 | **6** | `edge-gateway`, `customer-bff`, `payments-bff`, `payment-process`, `payments`, `ledger` |
| MVP | 5 | **10** (11 until `ledger` is removed, D-080) | POC without `ledger`, plus `backoffice-bff`, `iam`, `customer`, `payment-hub-acl` (`simulated` backend; replaces `rail-fast`, ADR-0008, D-079), `core-acl` (`simulated` backend) |
| Later (not committed, D-013) | 3 | 13 | `notification`, `screening-<provider>`, `onboarding-process`. A real core is a new backend of `core-acl`, and the first real hub a new backend of `payment-hub-acl`, not new services (D-079) |

`ledger` is counted in the POC, which runs it today, but leaves the digital bank by D-080: its code is removed by a follow-up issue and the MVP runs ten services. A thin register inside `payments` (hold references, the idempotency keys we sent, limit counters, Money Lock requests with their lien references; no balances, no postings) takes its remaining jobs, and `payments` calls `core-acl` directly. The hub checks funds by default (pattern A); a channel hold is an optional tenant setting (pattern B). `rail-giro`, `rail-meps` and `reconciliation` are no longer digital-bank services; rails, settlement and reconciliation belong to the bank's payment hub or to a later, separate HORUS Payment Hub accelerator (D-076).

A **service** here is a deployable with its own container image, Helm chart, semver version, API contract and, if it keeps state, its own database. Ten services carry the MVP (D-080 removes `ledger`). The customer channel has two BFFs, split by journey (section 2.2.1). The later three are named so the design leaves room for them; none is built before the product owner decides what comes after the MVP.

### 1.1 What is not a separate service

| Item | What it is instead | Why |
|---|---|---|
| Horus Process Engine and Rule Engine | Libraries embedded in `payment-process` (packages `io.github.dhluong90.bpm`) | ADR-0003: embedded engines, decisions and step state in the same transaction as the case. A remote engine adds a hop and a second failure domain to every step |
| Engine cockpit | Served by `payment-process` (engine cockpit module) on the internal ingress; in the MVP the back office reaches it through `backoffice-bff` | It reads the engine tables it sits beside; a separate service would read another service's tables |
| `customer-web` (PWA) and the back-office web app | Static bundles served by `customer-bff` and `backoffice-bff`; `payments-bff` serves API only, on the same origin through the edge | One origin per channel: no CORS, same-site cookies, one CSP (overview section 5) |
| Payment execution | Module of `payments` | One aggregate, one transaction (D-035) |
| Limits, limit counters, payment controls (customer limit, kill switch, operator block) | Rule sets in `payment-process` (`pay-limits`, per payment type); atomic counters per type and business day, and controls, are modules of `payments` ([payment-process-design.md](payment-process-design.md) section 4) | A limit check and the counter reservation must commit together; a separate service would need a saga for every payment |
| Ops floor: `UNKNOWN` resolution, hold expiry, four-eyes repair, status matching | Subprocesses in `payment-process` (`pay-unknown-outcome-v1`, `pay-repair-v1`); status matching with the hub (every order has one final hub status by T+1) in `payments`; hold expiry is a sweep of the register in `payments` (D-080) | Product owner decisions, 28 Nov and 8 Dec 2026: modules, not new services ([ADR-0007](../adr/0007-reusable-payment-subprocesses-and-bank-adaptation.md), [ADR-0008](../adr/0008-channel-stops-at-payment-hub.md)). The sub-ledger-to-core and FAST cycle report matches are superseded |
| Customer alerts (SMS, email) | Alerts module of `customer` behind a `NotificationPort`, with a mock notification server in `libs/adapter-sdk/mock-servers/`; the payment-status Web Push stays in `payments-bff` | `customer` already holds the contact data; keeping alerts there keeps personal data out of the money services |
| Sanctions screening provider | `ScreeningPort` in `payment-process` calling the HORUS screening adapter API (`/screening/v1`), implemented by a mock server in the MVP | Same pattern as the mock core (AP-24); `screening-<provider>` stays a later adapter service |
| Bank profile (tenant configuration pack) | Versioned bundle in `profiles/<tenant>/`, applied by `tools/apply-profile.sh` through the owning services' APIs with maker-checker | A runtime configuration service would duplicate data that `payments`, `ledger` and the Rule Engine own (ADR-0007 option 6) |
| Payment-type registry and biller directory | Modules of `payments` (D-037) | Same aggregate family, same maker-checker, read by the same process step |
| PayNow directory lookup and name check | Through `payment-hub-acl` (`POST /hub/v1/proxy-lookups`); the masked name is shown and not cached beyond the order | The bank's hub or PayNow gateway is the scheme participant (ADR-0008) |
| SGQR decode | Module of `payments` (EMVCo payload parsing, no network) | No scheme connection is needed to parse a QR payload |
| `core-acl` with the `simulated` backend | `adapters/core-acl` (Java, #269): the `simulated` backend is an in-memory core seeded with the demo accounts, with a control API for a down core, the "old core" mode, timeouts before or after apply, hold consumption and restrictions (D-079) | The Node 22 mock core in `libs/adapter-sdk/mock-servers/core` (D-033, D-039) stays only for `ledger` until `ledger` is removed (D-080) |
| `simulated` hub backend, biller registry simulator | The `simulated` backend of `payment-hub-acl` is in the service itself (Java, in memory, #269): accept, reject at submission and after acceptance with ISO codes, late, lost, duplicate and out-of-order statuses, timeout after receipt, not received, late landing, `PDNG` in an end-of-day window, return after settlement and recall, plus poll-only, "does not honour `validUntil`" and "cannot consume hold" modes (ADR-0008, D-079). The biller registry simulator stays a Node 22 mock server in `libs/adapter-sdk/mock-servers/` | Test systems, not product code; fault injection through their control API (DBK-F-023), never selected by a bank profile |
| `horus-commons`, `adapter-sdk` | Versioned libraries in `libs/` (D-034) | Shared code is a package, never a service |
| Keycloak, PostgreSQL, Kafka, Redis, schema registry | Infrastructure the bank operates (D-012) | Not HORUS code; `iam` wraps Keycloak |
| Edge per channel | One `edge-gateway` with one route set per channel host | Edge has no logic; routes are Helm values (D-019) |

## 2. Catalogue

Paths follow [AP-03](api-design-principles.md): `/v1` at a BFF, `/process/v1` at Process, `/api/v1` at a System domain service, `/hub/v1` and `/core/v1` at the ACLs, `/screening/v1`, `/fraud/v1` and `/notify/v1` at adapters (`/rail/v1` is withdrawn by ADR-0008). Topics follow D-031: one topic per producer, `<service>.events.v1`.

### 2.1 Edge

| Service | Stage | Bounded context, BIAN | Owns data | Sync API exposed | Events |
|---|---|---|---|---|---|
| `edge-gateway` (`platform/edge-gateway`) | POC | none: transport only | No database. Rate-limit counters and the idempotency pre-check cache in Redis (MVP; POC in memory) | Routes by path prefix on the customer host: `/v1/payments/**` to `payments-bff`, every other `/v1/**` to `customer-bff`; each route has its own rate limit. Process and System paths return `404` | None |

### 2.2 Experience

| Service | Stage | Bounded context, BIAN | Owns data | Sync API exposed | Events |
|---|---|---|---|---|---|
| `customer-bff` (`experience/customer-bff`) | POC | Customer channel shell (`<channel>-bff`); BIAN channel layer, no service domain | No database. Writes the session (`sess:`) and the Home projection (`home:`) in Redis. Serves the PWA bundle | POC: `POST /v1/sessions` (seeded login, profile `poc-login`), `DELETE /v1/sessions/current`, `GET /v1/home`, `GET /v1/accounts`. MVP adds: `GET /v1/activity` (cursor, from the `payments` query API), `GET`, `POST`, `DELETE /v1/payees` | Consumes `payments.events.v1` to keep the Home projection of recent payments. Publishes none. Calls `customer` for the account list (`GET /api/v1/parties/{partyId}/account-relationships`) and `payments` for the balances (`POST /api/v1/accounts/balances:query`), queries only (D-098); no longer `ledger` |
| `payments-bff` (`experience/payments-bff`) | POC | Customer channel, payments journey (`<journey>-bff`): internal transfer, PayNow, bill payment, status push | No database. Writes payment step state (`pay:`) in Redis; reads the session (`sess:`) read-only | POC: `POST /v1/payments` (202), `GET /v1/payments/{paymentId}`, `GET /v1/payments/stream` (server-sent events). MVP adds: `POST /v1/payments/proxy-lookups` (query), `GET /v1/payments/billers`, `POST /v1/payments/{paymentId}/step-up-challenges`, `POST /v1/payments/{paymentId}:authorise`, `GET`, `PUT /v1/payments/controls`, `POST /v1/payments/push-subscriptions` | Consumes `payments.events.v1` only to push status. Publishes none. Calls `payment-process` (commands), `payments` (queries) and in the MVP `iam` (step-up) |
| `backoffice-bff` (`experience/backoffice-bff`) | MVP | Operations channel | No database. Session in Redis. Serves the back-office bundle | `GET /v1/dashboard`, `GET /v1/approvals`, `POST /v1/approvals/{approvalId}:approve` and `:reject`, `GET`, `POST /v1/billers`, `GET /v1/payment-types`, `POST /v1/payment-blocks`, `GET /v1/payments/{paymentId}/trace`, rule-change requests forwarded to the engine API in `payment-process`, cockpit pages proxied | Consumes `payments.events.v1` and `payment-process.events.v1` to refresh the approvals badge. Publishes none |

#### 2.2.1 Journey BFFs inside one channel

The customer channel has one channel shell BFF and one BFF per isolated journey (D-049, split criteria in ADR-0005).

- `customer-bff` is the channel shell, named `<channel>-bff`. It serves the PWA bundle and owns login and the session, accounts and balances, payees, activity, Home, and every customer path that no journey BFF claims.
- `payments-bff` is a journey BFF, named `<journey>-bff`, and owns `/v1/<journey>/**`, here `/v1/payments/**`: money movement and its status push.
- The next journey split follows the same pattern, for example `onboarding-bff` under `/v1/onboarding/**`.

| Rule | How it works |
|---|---|
| Routing | The edge routes by path prefix: `/v1/payments/**` to `payments-bff`, the rest of `/v1/**` to `customer-bff`. The browser sees one origin, so the session cookie and CSP stay the same |
| One session | `customer-bff` is the only writer of the session in Redis. Both BFFs read the session cookie, load the session and validate the token in it on every request (T-03). Each BFF exchanges the token for its own downstream audiences (RFC 8693) |
| Step-up state | Payment step-up state (challenge id, step-up token bound to amount and payee) is written and read by `payments-bff` only. Login assurance lives in the session, which `payments-bff` reads |
| No BFF-to-BFF calls | Never. Data one BFF needs from another journey reaches it as events from the System layer |
| Home | Home calls only `customer-bff`. Recent payments on Home come from a projection in Redis that `customer-bff` builds from `payments.events.v1`; on a miss it rebuilds from the `payments` query API |
| Bulkheads | Separate deployments, replicas and autoscaling; separate edge routes and rate limits; separate HTTP client pools and circuit breakers per downstream; separate Kafka consumer groups. If `payments-bff` is down, sign-in, balances and Home still work. If `customer-bff` is down, existing sessions keep paying until they expire |
| Scopes | `customer-bff`: `accounts:read`, `activity:read`, `payees:read`, `payees:write`. `payments-bff`: `payments:read`, `payments:write`, `payment-controls:write`. Each BFF requests only its own scopes in the exchange |
| Contract | Each BFF has its own `api/openapi.yaml`; the PWA uses a generated client per BFF |

| Redis key | Writer | Readers | TTL |
|---|---|---|---|
| `sess:{sessionId}`: subject, tenant, encrypted token set, device, login assurance | `customer-bff` | `payments-bff`, read-only through a Redis ACL (`%R~sess:*`) | 15 minutes idle, 12 hours absolute [ASSUMPTION] |
| `pay:{sessionId}:{paymentId}`: review data, step-up challenge, step-up token | `payments-bff` | `payments-bff` | 10 minutes |
| `home:{tenantId}:{partyId}`: last 10 payments | `customer-bff` | `customer-bff` | 30 days; rebuilt on a miss |

```mermaid
flowchart LR
  APP["PWA, one origin"]
  GW["edge-gateway"]
  CB["customer-bff<br/>session, accounts, payees, activity, Home"]
  PB["payments-bff<br/>/v1/payments/**"]
  R[("Redis<br/>sess:, pay:, home:")]
  PP["payment-process"]
  SYS["ledger, customer, payments queries, iam"]
  K[("payments.events.v1")]
  APP -- "1. HTTPS" --> GW
  GW -- "2a. /v1/payments/**" --> PB
  GW -- "2b. other /v1/**" --> CB
  CB -- "3. writes sess:, home:" --> R
  PB -- "4. reads sess:, writes pay:" --> R
  PB -- "5. commands" --> PP
  PB -- "6. queries, step-up" --> SYS
  CB -- "7. queries" --> SYS
  K -. "8. status push" .-> PB
  K -. "9. Home projection" .-> CB
  classDef client fill:#E3F2FD,stroke:#1565C0,color:#16231F
  classDef host fill:#E8F5E9,stroke:#2E7D32,color:#16231F
  classDef engine fill:#E0F2F1,stroke:#00796B,stroke-width:2px,color:#16231F
  classDef db fill:#FFF8E1,stroke:#F9A825,color:#16231F
  class APP,GW,CB,PB client
  class SYS host
  class PP engine
  class R,K db
```

There is no edge between the two BFFs, by design.

### 2.3 Process

| Service | Stage | Bounded context, BIAN | Owns data | Sync API exposed | Events |
|---|---|---|---|---|---|
| `payment-process` (`process/payment-process`) | POC | Payment journey orchestration; BIAN Payment Initiation (command API) and the orchestration across Payment Order, Position Keeping and Payment Rail Operations | Database `payment_process`: engine tables `pre_*`, rule tables `rle_*`, case tables `prc_*` (payment case, payment-type read model, idempotency, outbox) | `POST /process/v1/payments` (202, ISO-shaped command, D-040), `GET /process/v1/payments/{paymentId}`, `POST /process/v1/payments/{paymentId}:authorise` (MVP), engine rule and cockpit APIs under `/process/v1/cockpit/**` and `/api/bpm/rules/v1/**` on the internal ingress only | Publishes `payment-process.events.v1`: `payment-process.instance.{started,incident-opened,migrated,ended}.v1`. Consumes `payments.events.v1` (hub outcome to correlate wait states) and `payments.payment-type.activated.v1` (read model) |

### 2.4 System: domain services

| Service | Stage | Bounded context, BIAN | Owns data | Sync API exposed | Events |
|---|---|---|---|---|---|
| `payments` (`services/payments`) | POC | Payment order and execution; BIAN Payment Order, Payment Execution, Party Reference Data Directory (proxy lookup facade) | Database `payments`: `pay_payment_order`, `pay_execution`, `pay_payment_type` (overview 3.3), `pay_biller` (MVP), `pay_limit_counter`, `pay_hold_register` (D-080: core hold reference, amount, account, expiry, state, the key we sent), `pay_payment_control` (MVP), `pay_held_payment`, `pay_held_payment_decision` and `pay_held_payment_audit` (D-149), `pay_idempotency`, `pay_inbox`, `pay_outbox` | Payment Order v2 (ADR-0009, D-084): `POST /api/v2/payment-orders` (one request, creditor by kind), `GET` list and by id, transitions `:activate`, `:validate`, `:hold-for-review`, `:clear-review`, `:block`, `:request-authorisation`, `:sign`, `:expire`, `:authorise`, `:reject`, `:submit-to-hub`, `:query-hub-status`, `:mark-status-unknown`, `:resolve`. Deprecated, sunset 2027-03-31: the v1 order operations and `/api/v1/fast-participants`. MVP: `POST /api/v1/proxy-lookups` (query), `GET`, `POST /api/v1/billers` and `:submit`, `:approve`, `:reject`, `GET`, `POST /api/v1/payment-types/{code}/versions` with the same transitions, `GET`, `PUT /api/v1/payment-controls/{partyId}`, `POST /api/v1/payment-blocks` with `:approve`, `GET`, `POST /api/v1/held-payment-decisions` with `:approve` and `:reject` (D-149). Read only, for `customer-bff`: `POST /api/v1/accounts/balances:query` (at most 50 ids, owned accounts only, read from the core and not stored, D-098) | Publishes `payments.events.v1`: `payments.order.*.v2` and `payments.order.authorised.v3` (ADR-0009), and until 2027-03-31 the deprecated `payments.order.*.v1` (overview 3.4, plus terminal `completed` and `failed`), `payments.payment-type.*.v1`, `payments.biller.*.v1`, `payments.control.*.v1`, `payments.held-payment-decision.*.v1`, `payments.hold.{placed,released,consumed}.v1` (D-080, replacing `ledger.hold.*`); every payment event keyed `tenantId:paymentId` (D-082). Consumes `payment-hub-acl.events.v1` (MVP; replaces `rail-fast.events.v1`, ADR-0008). Calls `payment-hub-acl` and `core-acl` |
| `ledger` (`services/ledger`) | POC; **leaves the digital bank (D-080)**, code removed by a follow-up issue; the design is parked for model F | Sub-ledger of the digital layer as built for the POC (replaced by the thin register in `payments` and core holds through `core-acl`); BIAN Position Keeping, Customer Position, Financial Accounting (sub-ledger part) | Database `ledger`: `led_account` (mirror and GL mapping), `led_hold`, `led_journal`, `led_journal_line`, `led_core_sync`, `led_idempotency`, `led_outbox` | `GET /api/v1/accounts` (accounts of the caller's party), `GET /api/v1/accounts/{accountId}/balance`, `POST /api/v1/holds`, `POST /api/v1/holds/{holdId}:capture`, `:release`, `GET /api/v1/journals/{journalId}` | Publishes `ledger.events.v1`: `ledger.hold.{placed,captured,released}.v1`, `ledger.journal.posted.v1`, `ledger.core-sync.{confirmed,failed}.v1`. Consumes none |
| `iam` (`services/iam`) | MVP | Party authentication over Keycloak; BIAN Party Authentication | Database `iam`: `iam_step_up_challenge`, `iam_outbox`. Users, passkeys and sessions stay in Keycloak's own database | `POST /api/v1/step-up-challenges` (bound to amount and payee hash), `POST /api/v1/step-up-challenges/{challengeId}:verify` (passkey assertion, returns a signed step-up token), `GET /api/v1/.well-known/jwks.json` for step-up tokens | Publishes `iam.events.v1`: `iam.step-up.{verified,failed,expired}.v1` (audit). Consumes none |
| `customer` (`services/customer`) | MVP | Party and payees; BIAN Party Reference Data Management (party view), Customer Product and Service Directory (payees) | Database `customer`: `cus_party`, `cus_payee`, `cus_outbox`. JPA allowed (no money, D-030) | `GET /api/v1/parties/me`, `GET`, `POST /api/v1/payees`, `DELETE /api/v1/payees/{payeeId}`, `GET /api/v1/payees/{payeeId}` (with the `new` flag) | Publishes `customer.events.v1`: `customer.payee.{added,removed,first-paid}.v1`. Consumes `payments.order.completed.v1` to clear the `new` flag on the first payment |

### 2.5 System: ACLs and adapters

| Service | Stage | Bounded context, BIAN | Owns data | Sync API exposed | Events |
|---|---|---|---|---|---|
| `payment-hub-acl` (`adapters/payment-hub-acl`; backend `simulated`, later one backend per hub family such as `aci`, chosen in the bank profile) | MVP | Anti-corruption layer to the bank's payment hub (D-079); BIAN Payment Rail Operations stays in the bank (ADR-0008) | Database `payment_hub`: `pha_submission` (one row per payment with `validUntil` and state), `pha_idempotency`, `pha_inbox` (hub message id), `pha_message_log` (every submission, status, recall request and hub event, keyed by `paymentId` and UETR), `pha_outbox`; a hub webhook is acknowledged only after that commit | Called by `payments` only: `POST /hub/v1/payment-orders` (`202` acknowledged, `422` refused with a canonical reason, `504 HUB_TIMEOUT` outcome not known; `Idempotency-Key` = `paymentId`; `validUntil`, D-083), `GET /hub/v1/payment-orders/{endToEndId}`, `:cancel`, `:recall`, `POST /hub/v1/proxy-lookups` (query), `POST /hub/v1/fx-quotes`, `GET /hub/v1/availability` | Publishes `payment-hub-acl.events.v1`, keyed `tenantId:paymentId`: `payment-hub.payment.{acknowledged,accepted,pending,sent,settled,rejected,returned}.v1`, `payment-hub.recall.answered.v1`, `payment-hub.credit.received.v1`. Hub mapping lives in the backend only; scheme messages stay in the bank's hub |
| `core-acl` (`adapters/core-acl`, `/core/v1`; backend `simulated`, later one backend per core such as `t24` or `finacle`, chosen in the bank profile) | MVP | Core banking anti-corruption layer (D-079); ADR-0004 `CorePort` over HTTP | Database `core_acl`: `cac_idempotency`, `cac_message_log` (every call, written before it is sent). The core is the book of record: no balances or holds here | Called by `payments` only (D-080): `GET /core/v1/accounts/{accountId}`, `POST /core/v1/holds`, `GET /core/v1/holds?reference=` (query before retry), `POST /core/v1/holds/{holdId}:release`, all keyed | None. A real core is a new backend of `core-acl` with the same API |

### 2.6 MVP payment process changes

The MVP payment process is built from reusable subprocesses, with methods and hub service levels as configuration and a bank profile per tenant (rails as plug-ins were withdrawn by [ADR-0008](../adr/0008-channel-stops-at-payment-hub.md); [ADR-0007](../adr/0007-reusable-payment-subprocesses-and-bank-adaptation.md), [payment-process-design.md](payment-process-design.md)). It adds no service. The new modules, APIs and events per service are listed in section 10.2 of the design. The edges it adds:

- `payment-process` calls `customer` (party facts, mandates, payee facts, alerts) and `iam` (device facts);
- `payment-process` calls the screening adapter API;
- `customer` calls the notification adapter API;
- `payment-process` consumes only `payments.events.v1` (D-082); `ledger.events.v1` is dropped with the ledger (D-080); inbound credits reach the digital bank only as hub credit advices for alerts (ADR-0008).

## 3. Diagrams

### 3.1 Context and security zones (MVP)

```mermaid
flowchart LR
  subgraph Public_Zone ["Public Zone"]
    PWA["customer-web PWA"]
    OPS["Back-office browser"]
  end
  subgraph DMZ_Zone ["Banking DMZ"]
    WAF["Bank WAF and load balancer"]
    GW["edge-gateway"]
  end
  subgraph Internal_Zone ["Internal Trusted Zone"]
    CB["customer-bff"]
    PB["payments-bff"]
    BB["backoffice-bff<br/>internal ingress"]
    PP["payment-process<br/>embedded engines and cockpit"]
    PAY["payments"]
    LED["ledger<br/>retiring, D-080"]
    IAM["iam"]
    CUS["customer"]
    KC["Keycloak"]
    RD[("Redis: session, step state")]
    K[("Kafka and schema registry")]
    DB[("PostgreSQL, one database per service")]
  end
  subgraph Core_Zone ["Core and External"]
    RF["payment-hub-acl<br/>egress allow-list"]
    FAST["Bank payment hub<br/>simulated backend in POC and MVP"]
    CORE["Bank core<br/>simulated backend in POC and MVP"]
  end
  subgraph Obs_Zone ["Observability"]
    OBS["OTLP traces, metrics, audit sink"]
  end
  PWA -- "1. HTTPS, Idempotency-Key, traceparent" --> WAF
  WAF -- "2. TLS, client IP" --> GW
  GW -- "3a. other /v1/**" --> CB
  GW -- "3b. /v1/payments/**" --> PB
  OPS -- "4. internal ingress, OIDC" --> BB
  PB -- "5. payment commands, 202" --> PP
  CB -- "6a. queries" --> LED & CUS & PAY
  PB -- "6b. queries, step-up" --> PAY & IAM
  CB & PB -. "6c. one session, single writer" .-> RD
  BB -- "7. approvals, configuration" --> PAY & PP
  PP -- "8. step calls, key = job id" --> PAY & LED
  PAY -- "9. mTLS, canonical order" --> RF
  RF -- "10. hub API" --> FAST
  LED -- "11. mTLS, /core/v1" --> CORE
  PAY & LED & PP & CUS & IAM -. "12. outbox events" .-> K
  CB & PB & BB & IAM -. "13. OIDC, JWKS, token exchange" .-> KC
  PP & PAY & LED -. "14. one database each" .-> DB
  PP & PAY & LED -. "15. traces, metrics, audit" .-> OBS
  classDef client fill:#E3F2FD,stroke:#1565C0,color:#16231F
  classDef host fill:#E8F5E9,stroke:#2E7D32,color:#16231F
  classDef engine fill:#E0F2F1,stroke:#00796B,stroke-width:2px,color:#16231F
  classDef db fill:#FFF8E1,stroke:#F9A825,color:#16231F
  classDef external fill:#F3E5F5,stroke:#6A1B9A,color:#16231F
  classDef obs fill:#ECEFF1,stroke:#546E7A,color:#16231F
  class PWA,OPS client
  class WAF,GW,CB,PB,BB,PAY,LED,IAM,CUS,KC host
  class PP engine
  class K,DB,RD db
  class RF,FAST,CORE external
  class OBS obs
  style Public_Zone fill:none,stroke:#9E9E9E,stroke-dasharray:5 5
  style DMZ_Zone fill:none,stroke:#EF6C00,stroke-dasharray:5 5
  style Internal_Zone fill:none,stroke:#1565C0,stroke-dasharray:5 5
  style Core_Zone fill:none,stroke:#6A1B9A,stroke-dasharray:5 5
  style Obs_Zone fill:none,stroke:#546E7A,stroke-dasharray:5 5
```

Zone checks: the edge routes only BFF paths, by prefix; the two customer BFFs never call each other; the back office has no public route; only `payment-hub-acl` and `core-acl` reach outside; HORUS never connects to a scheme; Process has no egress beyond System.

### 3.2 Service and dependency map

Solid arrows are synchronous HTTP calls, dotted arrows are events. Calls go downward only (T-01, D-022). The POC runs the six services with a thick border and the mock core. There is no edge between BFFs.

```mermaid
flowchart TB
  subgraph EDGE ["Edge"]
    GW["edge-gateway<br/>POC"]
  end
  subgraph EXP ["Experience"]
    CB["customer-bff<br/>POC"]
    PB["payments-bff<br/>POC"]
    BB["backoffice-bff<br/>MVP"]
  end
  subgraph PRC ["Process"]
    PP["payment-process<br/>POC, engines embedded"]
  end
  subgraph SYS ["System"]
    PAY["payments<br/>POC"]
    LED["ledger<br/>POC, retiring (D-080)"]
    IAM["iam<br/>MVP"]
    CUS["customer<br/>MVP"]
    RF["payment-hub-acl<br/>MVP"]
    CORE["core-acl /core/v1<br/>simulated backend"]
  end
  GW -- "1a" --> CB
  GW -- "1b. /v1/payments/**" --> PB
  PB -- "2. commands" --> PP
  CB -- "3. queries" --> LED
  CB -- "4. queries, MVP" --> PAY & CUS
  PB -- "5. queries, step-up" --> PAY & IAM
  BB -- "6. MVP" --> PP & PAY
  PP -- "7. steps" --> PAY
  PP -- "8. steps" --> LED
  PP -- "8b. facts, alerts, MVP" --> CUS & IAM
  PAY -- "9. MVP" --> RF
  LED -- "10" --> CORE
  RF -. "11. hub outcome" .-> PAY
  PAY -. "12. order events" .-> PP
  PAY -. "13a. status push" .-> PB
  PAY -. "13b. Home projection" .-> CB
  PAY -. "14. first payment, MVP" .-> CUS
  classDef client fill:#E3F2FD,stroke:#1565C0,color:#16231F
  classDef host fill:#E8F5E9,stroke:#2E7D32,color:#16231F
  classDef engine fill:#E0F2F1,stroke:#00796B,stroke-width:2px,color:#16231F
  classDef external fill:#F3E5F5,stroke:#6A1B9A,color:#16231F
  classDef poc stroke-width:3px
  class GW,CB,PB,BB client
  class PAY,LED,IAM,CUS host
  class PP engine
  class RF,CORE external
  class GW,CB,PB,PP,PAY,LED poc
```

### 3.3 Internal transfer (POC) across services

This is the POC as built, with `ledger` placing the core hold and posting. After D-080 the same journey goes `payments` to `core-acl` for the optional hold, and the core posts; the PayNow flow in section 3.4 shows the target shape.

Event-driven first (D-020): the command returns `202` after TX1, and the result reaches the PWA as a push from `payments-bff`. `customer-bff` sees the same event for the Home projection; the two BFFs never call each other. Every call to another service runs outside any database transaction (T-07). Retries belong to the engine only (T-08).

```mermaid
sequenceDiagram
  autonumber
  participant App as PWA
  participant GW as edge-gateway
  participant PB as payments-bff
  participant R as Redis
  participant PP as payment-process
  participant PAY as payments
  participant LED as ledger
  participant CORE as mock core
  participant CB as customer-bff
  App->>GW: POST /v1/payments, SGD 200.00, Idempotency-Key k1
  GW->>PB: prefix /v1/payments/**, token verified
  PB->>R: read sess:{id}, read-only
  R-->>PB: subject, tenant, token
  PB->>PP: POST /process/v1/payments, INTERNAL_TRANSFER_SG, key k1
  rect rgb(232,245,233)
    Note over PP: TX1: case (tenant, k1), mint paymentId and UETR, rule pay-limits returns the daily limit, outbox
  end
  PP-->>PB: 202, Location /process/v1/payments/{id}
  PB-->>App: 202, Location /v1/payments/{id}
  PP->>PAY: POST /api/v1/payment-orders with the decided limit, key = job id, no TX open
  alt used today + amount above the limit
    rect rgb(255,235,238)
      Note over PAY: PAY TX: order REJECTED, nothing reserved, outbox
    end
    PAY-->>PP: 422 LIMIT_EXCEEDED
    rect rgb(255,235,238)
      Note over PP: TX2: case REJECTED, outbox
    end
  else within limit
    rect rgb(255,248,225)
      Note over PAY: PAY TX: order INITIATED, reserve limit counter, outbox
    end
    PAY-->>PP: 201 INITIATED
    PP->>LED: POST /api/v1/holds, key = job id
    LED->>CORE: POST /core/v1/holds, outside the ledger TX
    CORE-->>LED: hold reference
    rect rgb(255,248,225)
      Note over LED: LED TX: hold RESERVED with core reference, outbox
    end
    LED-->>PP: 201 holdId
    PP->>LED: POST /api/v1/holds/{holdId}:capture, key = job id
    LED->>CORE: POST /core/v1/postings with hold reference, key = journalId
    CORE-->>LED: core journal id
    rect rgb(255,248,225)
      Note over LED: LED TX: balanced journal, core-synced, outbox
    end
    LED-->>PP: 201 journalId
    PP->>PAY: POST /api/v1/payment-orders/{id}:complete, key = job id
    rect rgb(232,245,233)
      Note over PAY,PP: PAY TX: order COMPLETED, outbox. Then PP TX3: case ended, outbox
    end
  end
  PAY--)PB: payments.order.completed.v1 or rejected.v1 on Kafka
  PB--)App: server-sent event, then GET /v1/payments/{id} as fallback
  PAY--)CB: same event, own consumer group
  CB->>R: update home:{tenant}:{party}, Home shows it on next load
```

### 3.4 PayNow (MVP) across services

The hand-off to the bank's payment hub is an async wait state: no thread and no connection is held while the hub works. A timeout leads to a status query, never a resubmit (PAY-R-020). Compensation runs in reverse order. The hold is optional (pattern B, D-080): `payments` places it through `core-acl` and keeps the reference in its register; by default the hub checks funds itself. Calls are synchronous up to the hub's acknowledgement and events after it (D-082); every submission carries `validUntil` (D-083). Detail: [payment flow design](payment-flow-design.md).

```mermaid
sequenceDiagram
  autonumber
  participant App as PWA
  participant PB as payments-bff
  participant IAM as iam
  participant PP as payment-process
  participant PAY as payments
  participant CA as core-acl
  participant RF as payment-hub-acl
  participant FAST as Bank payment hub (simulated backend)
  App->>PB: POST /v1/payments/proxy-lookups, mobile in body
  PB->>PAY: POST /api/v1/proxy-lookups
  PAY->>RF: POST /hub/v1/proxy-lookups
  RF-->>PAY: masked name BEN L**
  PAY-->>PB: masked name
  PB-->>App: show BEN L** before review
  App->>PB: POST /v1/payments, SG_PAYNOW_OUT, SGD 500.00, key k1
  PB->>PP: POST /process/v1/payments, key k1
  rect rgb(232,245,233)
    Note over PP: TX1: case, UETR, rules pay-limits, pay-step-up: new payee, step-up required
  end
  PP-->>PB: 202, PENDING_AUTH, step-up needed
  PP->>PAY: POST /api/v1/payment-orders, key = job id
  PAY-->>PP: 201 INITIATED, counters reserved
  PB->>IAM: POST /api/v1/step-up-challenges, amount and payee hash
  Note over PB: writes pay:{session}:{id} with the challenge id
  App->>PB: POST /v1/payments/{id}/step-up-challenges, passkey assertion
  PB->>IAM: POST /api/v1/step-up-challenges/{id}:verify
  IAM-->>PB: step-up token, stored in pay: only
  PB->>PP: POST /process/v1/payments/{id}:authorise, step-up token, key k2
  rect rgb(232,245,233)
    Note over PP: TX2: verify token binding, correlate message, cancel 300 s timer
  end
  opt pattern B, channel hold
    PP->>PAY: POST /api/v1/payment-orders/{id}/holds, key = job id
    PAY->>CA: POST /core/v1/holds, same key, outside any TX
    CA-->>PAY: core hold reference
    PAY-->>PP: 201, register row HELD
  end
  rect rgb(232,245,233)
    Note over PP: TX3: rules pay-hub-routing, pay-fee-fx: service level INSTANT, arm status timer
  end
  PP->>PAY: POST /api/v1/payment-orders/{id}:submit, key = step key
  PAY->>RF: POST /hub/v1/payment-orders, Idempotency-Key = paymentId, UETR, validUntil
  RF->>FAST: hub-native order
  FAST-->>RF: accepted (ACCP)
  RF-->>PAY: 202, hubReference
  PAY-->>PP: 202 ROUTED
  Note over PP,FAST: async wait state, nothing held
  alt hub settles
    FAST--)RF: settled (ACSC)
    RF--)PAY: payment-hub.payment.settled.v1
    PAY--)PP: payments.order.settled.v1
    rect rgb(232,245,233)
      Note over PP: TX4: correlate, cancel timer, SETTLED, the hub debited the account against the hold
    end
  else hub rejects, or timer then a status query says rejected
    rect rgb(255,235,238)
      Note over PP: TX4: submission failed, start compensation in reverse order
    end
    opt a hold was placed
      PP->>PAY: POST /api/v1/payment-orders/{id}/holds/{holdId}:release, key = compensation job id
      PAY->>CA: POST /core/v1/holds/{holdId}:release, same key
    end
    PP->>PAY: POST /api/v1/payment-orders/{id}:fail, counters released
  end
  PAY--)PB: payments.order.settled.v1 or failed.v1
  PB--)App: push: paid, or your money was not moved
```

## 4. Why each split exists

| Service | Independent deployability | Data ownership | Change cadence | Scaling | Security boundary |
|---|---|---|---|---|---|
| `edge-gateway` | Bank operations change routes and limits by Helm values | None | Rare | Horizontal, stateless | The only service in the DMZ |
| `customer-bff` | Released with the PWA shell | None (session, Home projection in Redis) | Fastest: every screen change | Follows sign-in and browsing traffic | Owns the session; no money scope |
| `payments-bff` | Released with the payment journeys | None (payment step state in Redis) | Fast, but under payment change control | Follows payment peaks (salary day) without starving sign-in | Money-moving scopes and step-up live only here; its own bulkhead |
| `backoffice-bff` | Released with the back-office UI | None | Fast | Small | Internal ingress only; operator scopes |
| `payment-process` | Process and rule changes ship as definitions under maker-checker, without redeploying System | Engine and case tables | Configuration daily, code rarely | The capacity hotspot (overview section 8): its own database | Runs the decisions the audit trail relies on |
| `payments` | Owns the order lifecycle every journey uses | Orders, types, billers, counters, controls | Medium | One transaction per step | Money state |
| `ledger` (retiring, D-080) | Kept only until its code is removed; the design is parked for model F | Holds, journals, core sync (POC only) | None | Not on the MVP path | `core-acl` is now called by `payments` |
| `iam` | Follows the bank's authentication policy and Keycloak upgrades | Step-up challenges | Per regulation | Small | Credentials and transaction signing |
| `customer` | Party data changes with onboarding later | Party and payees (personal data) | Medium | Small | Personal data under PDPA and banking secrecy, kept out of the money services |
| `payment-hub-acl` | Changes per hub vendor and hub release, not per scheme | Message log | Per hub release | One submission and a few status queries per payment | Egress to the bank's hub, mTLS, its own zone |

### 4.1 Candidate splits rejected

| Candidate | Rejected because |
|---|---|
| `payment-order` and `payment-execution` as two services | One aggregate and one transaction; the split adds a saga for no scaling gain (D-035) |
| A `limits` service | The limit decision is a rule, and the counter must reserve in the same transaction as the order; a remote call per payment adds a failure mode |
| A `payment-config` or `payment-type` service | `payments` owns the registry and its maker-checker (D-037); the process keeps a read model |
| A `biller` adapter or biller directory service | In the MVP billers are HORUS records with maker-checker, paid over FAST to the collection account (business flows 1.3). An adapter returns only when an external biller aggregator is connected |
| A separate PayNow directory adapter | Proxy lookup goes through the bank's hub (ADR-0008) |
| `notification` in the MVP | The anti-scam alerts (product owner decision, 28 Nov 2026) are sent by the alerts module of `customer` through a `NotificationPort`, and the payment-status Web Push stays in `payments-bff`. Templates, delivery logs and more channels justify a `notification` service later. Refines D-051 |
| `reconciliation` in the digital bank | Superseded by ADR-0008: the bank's hub reconciles against the schemes and statements and the core GL against the hub; the digital bank keeps status matching with the hub as a module of `payments` |
| One adapter service per rail family (`rail-fast`, `rail-giro`, `rail-meps`) | Withdrawn by ADR-0008: the bank's payment hub connects to the schemes; the digital bank needs one ACL, `payment-hub-acl`, with one backend per hub family |
| Process Engine or Rule Engine as servers | ADR-0003: embedded libraries, no extra hop, decisions in the step transaction |
| Cockpit as a service | It reads engine tables, which only `payment-process` may read |
| Ledger split into accounts, journals and core sync | One transaction holds a journal, its lines and its sync state |
| `customer` split into party and payees | Same personal data, same owner, small |
| Step-up inside a BFF | The step-up token is a credential `payment-process` trusts; it must come from a System service with its own keys, not from the channel |
| Payees inside `payments` | Payees are personal data with their own lifecycle and later feed onboarding; keeping them out of the money service keeps PDPA scope small |
| A BFF per device form factor | One codebase builds web and PWA (D-028) |
| More journey BFFs now (`accounts-bff`, `payees-bff`) | No money, the same assurance level and the same load as the shell; they fail the split criteria in ADR-0005 |
| `payments-bff` calling `customer-bff` for the session or for Home data | BFFs never call each other; the session is shared through Redis with one writer, and Home reads a projection fed by events |

### 4.2 Clarification of T-01 for maker-checker on configuration

T-01 sends every command that waits for a person to the Process layer. A maker-checker on one configuration record (a biller, a payment-type version, a payment block) is two short commands on one aggregate, `:submit` and `:approve`, with the four-eyes check inside `payments`. It is state on the aggregate, not a journey, so `backoffice-bff` calls `payments` for these. Rule changes such as a limit (DBK-F-015) go to the Rule Engine's maker-checker in `payment-process`. A configuration change that touches several services would be a process.

## 5. Numbers

The POC and MVP are not about production (D-011). These numbers check that ten services do not create a bottleneck the demo would hit, and show where 10x would hurt first.

| Item | Estimate |
|---|---|
| Synchronous hops for one internal transfer | 1 to the edge, 1 to the BFF, 1 to Process before `202`; then 6 step calls (create, hold, core hold, capture, core post, complete) off the user path |
| First response (`202`) p99 budget | edge 5 ms + BFF 10 ms + Process TX1 with one rule 30 ms + network 3 x 2 ms = about 51 ms, under a 100 ms target [ASSUMPTION] |
| End-to-end internal transfer | 6 step calls x (p99 20 ms + core 300 ms for the 2 core calls) = about 0.8 s, inside the 2 s push target of DBK-F-004 |
| Database transactions per payment | Process 3 to 5, `payments` 2 to 3, `ledger` 2 |
| At 100 payments a second (10x a busy demo bank [ASSUMPTION]) | Process 500 TX/s x 5 ms = 2.5 busy connections on average; a pool of 20 covers p99 bursts of 8x. `payments` and `ledger` about 250 TX/s each. Core: 200 calls/s, the real limit to measure per core (ADR-0004) |
| Kafka | About 10 events per payment, 1,000 events/s at 100 payments a second, well within one 3-broker cluster |
| BFF bulkheads | `payments-bff`: at most 50 concurrent calls to `payment-process` and 20 to each System service [ASSUMPTION]; `customer-bff`: its own pools to `ledger`, `customer` and `payments`. A slow `payment-process` fills only the payments pools |
| Shared Redis | One Redis, separate ACL users per BFF; a session read is one `GET` of about 2 KB, under 1 ms, on every request to either BFF |
| Pods for the MVP demo | 10 services x 1 replica, plus PostgreSQL, Kafka, Redis, Keycloak, schema registry and 2 mock servers: 17 containers on one laptop or one small node |

## 6. Repository and skeleton alignment

| Service | Folder | Scaffold kind (D-024) | In the build skeleton (issue #6) |
|---|---|---|---|
| `edge-gateway` | `platform/edge-gateway` | `edge` | Not yet: kind `edge` is not scaffolded |
| `customer-bff` | `experience/customer-bff` | `bff` | Yes |
| `payments-bff` | `experience/payments-bff` | `bff` | Not yet: add with `tools/new-service.sh bff payments-bff` |
| `payment-process` | `process/payment-process` | `process` | Yes |
| `payments` | `services/payments` | `domain` | Yes |
| `ledger` | `services/ledger` | `domain` | Yes; this repository, D-050; leaves the digital bank (D-080), removed by a follow-up issue |
| mock core (for `ledger` only, D-080) | `libs/adapter-sdk/mock-servers/core` | mock server | Yes; removed with `ledger` |
| `backoffice-bff`, `iam`, `customer` | `experience/backoffice-bff`, `services/iam`, `services/customer` | `bff`, `domain`, `domain` | MVP |
| `payment-hub-acl` | `adapters/payment-hub-acl` | `adapter` | MVP (replaces `rail-fast`, ADR-0008) |
| `core-acl` | `adapters/core-acl` | `adapter` | MVP (`simulated` backend, D-079) |

Overview section 7 says the Ledger, Customer, IAM and Notification come from the platform release line. Those platform products have documents but no code yet, so the POC cannot consume them as images. This catalogue therefore builds `ledger`, `customer` and `iam` here, as folders that can move to their own repository later. The product owner confirmed this on 27 Nov 2026 (D-050).
