# Service catalogue

_Status: proposed, 26 Nov 2026, for the product owner's decision ([ADR-0005](../adr/0005-service-catalogue.md)). Once accepted, this page is the one list of deployable services; the table in [overview.md](overview.md) section 6 points here. API and event rules: [api-design-principles.md](api-design-principles.md) and [ADR-0006](../adr/0006-api-design-and-contract-testing.md)._

## 1. The count

| Stage | New services | Running services | Names |
|---|---:|---:|---|
| POC | 5 | **5** | `edge-gateway`, `customer-bff`, `payment-process`, `payments`, `ledger` |
| MVP | 4 | **9** | POC plus `backoffice-bff`, `iam`, `customer`, `rail-fast` |
| Later (not committed, D-013) | 7 | 16 | `notification`, `reconciliation`, `core-<family>` (first real core), `rail-giro`, `rail-meps`, `screening-<provider>`, `onboarding-process` |

A **service** here is a deployable with its own container image, Helm chart, semver version, API contract and, if it keeps state, its own database. Nine services carry the MVP. The later seven are named so the design leaves room for them; none is built before the product owner decides what comes after the MVP.

### 1.1 What is not a separate service

| Item | What it is instead | Why |
|---|---|---|
| Horus Process Engine and Rule Engine | Libraries embedded in `payment-process` (packages `io.github.dhluong90.bpm`) | ADR-0003: embedded engines, decisions and step state in the same transaction as the case. A remote engine adds a hop and a second failure domain to every step |
| Engine cockpit | Served by `payment-process` (engine cockpit module) on the internal ingress; in the MVP the back office reaches it through `backoffice-bff` | It reads the engine tables it sits beside; a separate service would read another service's tables |
| `customer-web` (PWA) and the back-office web app | Static bundles served by `customer-bff` and `backoffice-bff` | One origin per channel: no CORS, same-site cookies, one CSP (overview section 5) |
| Payment execution | Module of `payments` | One aggregate, one transaction (D-035) |
| Limits, limit counters, payment controls (customer limit, pause, operator block) | Rule sets in `payment-process` (`pay-limits`); counters and controls are a module of `payments` | A limit check and the counter reservation must commit with the order; a separate service would need a saga for every payment |
| Payment-type registry and biller directory | Modules of `payments` (D-037) | Same aggregate family, same maker-checker, read by the same process step |
| PayNow directory (CAS) lookup | Inside `rail-fast` | One adapter per rail family; PayNow is an overlay on FAST (D-035) |
| Mock core | Node 22 mock server in `libs/adapter-sdk/mock-servers/core`, a simulator profile (D-033, D-039) | It implements the HORUS core adapter API (`/core/v1`) directly, so no Java core adapter is needed until a real core is chosen (D-009) |
| FAST and PayNow simulator, biller registry simulator | Node 22 mock servers in `libs/adapter-sdk/mock-servers/` | Simulators, not product code; fault injection through their control API (DBK-F-023) |
| `horus-commons`, `adapter-sdk` | Versioned libraries in `libs/` (D-034) | Shared code is a package, never a service |
| Keycloak, PostgreSQL, Kafka, Redis, schema registry | Infrastructure the bank operates (D-012) | Not HORUS code; `iam` wraps Keycloak |
| Edge per channel | One `edge-gateway` with one route set per channel host | Edge has no logic; routes are Helm values (D-019) |

## 2. Catalogue

Paths follow [AP-03](api-design-principles.md): `/v1` at a BFF, `/process/v1` at Process, `/api/v1` at a System domain service, `/rail/v1` and `/core/v1` at adapters. Topics follow D-031: one topic per producer, `<service>.events.v1`.

### 2.1 Edge

| Service | Stage | Bounded context, BIAN | Owns data | Sync API exposed | Events |
|---|---|---|---|---|---|
| `edge-gateway` (`platform/edge-gateway`) | POC | none: transport only | No database. Rate-limit counters and the idempotency pre-check cache in Redis (MVP; POC in memory) | Routes `/v1/**` per channel host to its BFF; nothing else. Process and System paths return `404` | None |

### 2.2 Experience

| Service | Stage | Bounded context, BIAN | Owns data | Sync API exposed | Events |
|---|---|---|---|---|---|
| `customer-bff` (`experience/customer-bff`) | POC | Customer channel; BIAN channel layer, no service domain | No database. Step state with a TTL in Redis (login, step-up, review screens). Serves the PWA bundle | POC: `POST /v1/sessions` (seeded login, profile `poc-login`), `GET /v1/home`, `GET /v1/accounts`, `POST /v1/transfers` (202), `GET /v1/transfers/{transferId}`, `GET /v1/notifications/stream` (server-sent events). MVP adds: `POST /v1/proxy-lookups`, `GET /v1/billers`, `GET`, `POST`, `DELETE /v1/payees`, `POST /v1/transfers/{transferId}:authorise`, `GET`, `PUT /v1/payment-controls`, `POST /v1/push-subscriptions` | Consumes `payments.events.v1` (terminal and status events) only to push status (T-06). Publishes none |
| `backoffice-bff` (`experience/backoffice-bff`) | MVP | Operations channel | No database. Session in Redis. Serves the back-office bundle | `GET /v1/dashboard`, `GET /v1/approvals`, `POST /v1/approvals/{approvalId}:approve` and `:reject`, `GET`, `POST /v1/billers`, `GET /v1/payment-types`, `POST /v1/payment-blocks`, `GET /v1/payments/{paymentId}/trace`, rule-change requests forwarded to the engine API in `payment-process`, cockpit pages proxied | Consumes `payments.events.v1` and `payment-process.events.v1` to refresh the approvals badge. Publishes none |

### 2.3 Process

| Service | Stage | Bounded context, BIAN | Owns data | Sync API exposed | Events |
|---|---|---|---|---|---|
| `payment-process` (`process/payment-process`) | POC | Payment journey orchestration; BIAN Payment Initiation (command API) and the orchestration across Payment Order, Position Keeping and Payment Rail Operations | Database `payment_process`: engine tables `pre_*`, rule tables `rle_*`, case tables `prc_*` (payment case, payment-type read model, idempotency, outbox) | `POST /process/v1/payments` (202, ISO-shaped command, D-040), `GET /process/v1/payments/{paymentId}`, `POST /process/v1/payments/{paymentId}:authorise` (MVP), engine rule and cockpit APIs under `/process/v1/cockpit/**` and `/api/bpm/rules/v1/**` on the internal ingress only | Publishes `payment-process.events.v1`: `payment-process.instance.{started,incident-opened,migrated,ended}.v1`. Consumes `payments.events.v1` (rail outcome to correlate wait states) and `payments.payment-type.activated.v1` (read model) |

### 2.4 System: domain services

| Service | Stage | Bounded context, BIAN | Owns data | Sync API exposed | Events |
|---|---|---|---|---|---|
| `payments` (`services/payments`) | POC | Payment order and execution; BIAN Payment Order, Payment Execution, Party Reference Data Directory (proxy lookup facade) | Database `payments`: `pay_payment_order`, `pay_execution`, `pay_payment_type` (overview 3.3), `pay_biller` (MVP), `pay_limit_counter`, `pay_payment_control` (MVP), `pay_idempotency`, `pay_outbox` | `POST /api/v1/payment-orders`, `GET /api/v1/payment-orders/{paymentId}`, `POST /api/v1/payment-orders/{paymentId}:execute` (MVP), `:complete`, `:fail`. MVP: `POST /api/v1/proxy-lookups` (query), `GET`, `POST /api/v1/billers` and `:submit`, `:approve`, `:reject`, `GET`, `POST /api/v1/payment-types/{code}/versions` with the same transitions, `GET`, `PUT /api/v1/payment-controls/{partyId}`, `POST /api/v1/payment-blocks` with `:approve` | Publishes `payments.events.v1`: `payments.order.*.v1` (overview 3.4, plus terminal `completed` and `failed`), `payments.payment-type.*.v1`, `payments.biller.*.v1`, `payments.control.*.v1`. Consumes `rail-fast.events.v1` (MVP) |
| `ledger` (`services/ledger`) | POC | Sub-ledger of the digital layer; BIAN Position Keeping, Customer Position, Financial Accounting (sub-ledger part) | Database `ledger`: `led_account` (mirror and GL mapping), `led_hold`, `led_journal`, `led_journal_line`, `led_core_sync`, `led_idempotency`, `led_outbox` | `GET /api/v1/accounts` (accounts of the caller's party), `GET /api/v1/accounts/{accountId}/balance`, `POST /api/v1/holds`, `POST /api/v1/holds/{holdId}:capture`, `:release`, `GET /api/v1/journals/{journalId}` | Publishes `ledger.events.v1`: `ledger.hold.{placed,captured,released}.v1`, `ledger.journal.posted.v1`, `ledger.core-sync.{confirmed,failed}.v1`. Consumes none |
| `iam` (`services/iam`) | MVP | Party authentication over Keycloak; BIAN Party Authentication | Database `iam`: `iam_step_up_challenge`, `iam_outbox`. Users, passkeys and sessions stay in Keycloak's own database | `POST /api/v1/step-up-challenges` (bound to amount and payee hash), `POST /api/v1/step-up-challenges/{challengeId}:verify` (passkey assertion, returns a signed step-up token), `GET /api/v1/.well-known/jwks.json` for step-up tokens | Publishes `iam.events.v1`: `iam.step-up.{verified,failed,expired}.v1` (audit). Consumes none |
| `customer` (`services/customer`) | MVP | Party and payees; BIAN Party Reference Data Management (party view), Customer Product and Service Directory (payees) | Database `customer`: `cus_party`, `cus_payee`, `cus_outbox`. JPA allowed (no money, D-030) | `GET /api/v1/parties/me`, `GET`, `POST /api/v1/payees`, `DELETE /api/v1/payees/{payeeId}`, `GET /api/v1/payees/{payeeId}` (with the `new` flag) | Publishes `customer.events.v1`: `customer.payee.{added,removed,first-paid}.v1`. Consumes `payments.order.completed.v1` to clear the `new` flag on the first payment |

### 2.5 System: adapters

| Service | Stage | Bounded context, BIAN | Owns data | Sync API exposed | Events |
|---|---|---|---|---|---|
| `rail-fast` (`adapters/rail-fast`) | MVP | FAST and PayNow; BIAN Payment Rail Operations | Database `rail_fast`: `rfa_message_log` (every pacs.008, pacs.002, pacs.028 and CAS call, keyed by UETR), `rfa_outbox` | Called by `payments` only: `POST /rail/v1/credit-transfers` (202), `POST /rail/v1/status-enquiries`, `POST /rail/v1/proxy-lookups` (query) | Publishes `rail-fast.events.v1`: `rail.credit-transfer.{accepted,rejected,status-unknown}.v1`. ISO 20022 mapping lives here only (D-040) |
| Core adapter API, implemented by the mock core | POC (mock) | Core banking anti-corruption layer; ADR-0004 `CorePort` over HTTP | The mock keeps state in memory from its seed | Called by `ledger` only: `/core/v1/accounts/{accountId}`, `/core/v1/holds`, `/core/v1/postings`, `/core/v1/postings/{key}`, `/core/v1/availability`, `/core/v1/gl-batches` | None. A real `core-<family>` adapter later is a service with the same API |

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
    BB["backoffice-bff<br/>internal ingress"]
    PP["payment-process<br/>embedded engines and cockpit"]
    PAY["payments"]
    LED["ledger"]
    IAM["iam"]
    CUS["customer"]
    KC["Keycloak"]
    K[("Kafka and schema registry")]
    DB[("PostgreSQL, one database per service")]
  end
  subgraph Core_Zone ["Core and External"]
    RF["rail-fast adapter<br/>egress allow-list"]
    FAST["FAST and PayNow CAS<br/>simulator in POC and MVP"]
    CORE["Bank core<br/>mock core in POC and MVP"]
  end
  subgraph Obs_Zone ["Observability"]
    OBS["OTLP traces, metrics, audit sink"]
  end
  PWA -- "1. HTTPS, Idempotency-Key, traceparent" --> WAF
  WAF -- "2. TLS, client IP" --> GW
  GW -- "3. verified token, /v1 routes only" --> CB
  OPS -- "4. internal ingress, OIDC" --> BB
  CB -- "5. payment commands, 202" --> PP
  CB -- "6. queries, step-up" --> LED & CUS & IAM & PAY
  BB -- "7. approvals, configuration" --> PAY & PP
  PP -- "8. step calls, key = job id" --> PAY & LED
  PAY -- "9. mTLS, canonical command" --> RF
  RF -- "10. ISO 20022" --> FAST
  LED -- "11. mTLS, /core/v1" --> CORE
  PAY & LED & PP & CUS & IAM -. "12. outbox events" .-> K
  CB & BB & IAM -. "13. OIDC, JWKS, token exchange" .-> KC
  PP & PAY & LED -. "14. one database each" .-> DB
  PP & PAY & LED -. "15. traces, metrics, audit" .-> OBS
  classDef client fill:#E3F2FD,stroke:#1565C0,color:#16231F
  classDef host fill:#E8F5E9,stroke:#2E7D32,color:#16231F
  classDef engine fill:#E0F2F1,stroke:#00796B,stroke-width:2px,color:#16231F
  classDef db fill:#FFF8E1,stroke:#F9A825,color:#16231F
  classDef external fill:#F3E5F5,stroke:#6A1B9A,color:#16231F
  classDef obs fill:#ECEFF1,stroke:#546E7A,color:#16231F
  class PWA,OPS client
  class WAF,GW,CB,BB,PAY,LED,IAM,CUS,KC host
  class PP engine
  class K,DB db
  class RF,FAST,CORE external
  class OBS obs
  style Public_Zone fill:none,stroke:#9E9E9E,stroke-dasharray:5 5
  style DMZ_Zone fill:none,stroke:#EF6C00,stroke-dasharray:5 5
  style Internal_Zone fill:none,stroke:#1565C0,stroke-dasharray:5 5
  style Core_Zone fill:none,stroke:#6A1B9A,stroke-dasharray:5 5
  style Obs_Zone fill:none,stroke:#546E7A,stroke-dasharray:5 5
```

Zone checks: the edge routes only BFF paths; the back office has no public route; only `rail-fast` and the core adapter reach outside; Process has no egress beyond System.

### 3.2 Service and dependency map

Solid arrows are synchronous HTTP calls, dotted arrows are events. Calls go downward only (T-01, D-022). The POC runs the five services with a thick border and the mock core.

```mermaid
flowchart TB
  subgraph EDGE ["Edge"]
    GW["edge-gateway<br/>POC"]
  end
  subgraph EXP ["Experience"]
    CB["customer-bff<br/>POC"]
    BB["backoffice-bff<br/>MVP"]
  end
  subgraph PRC ["Process"]
    PP["payment-process<br/>POC, engines embedded"]
  end
  subgraph SYS ["System"]
    PAY["payments<br/>POC"]
    LED["ledger<br/>POC"]
    IAM["iam<br/>MVP"]
    CUS["customer<br/>MVP"]
    RF["rail-fast<br/>MVP"]
    CORE["core adapter API<br/>mock core"]
  end
  GW -- "1" --> CB
  CB -- "2. commands" --> PP
  CB -- "3. queries" --> LED
  CB -- "4. queries, MVP" --> PAY & CUS
  CB -- "5. step-up, MVP" --> IAM
  BB -- "6. MVP" --> PP & PAY
  PP -- "7. steps" --> PAY
  PP -- "8. steps" --> LED
  PAY -- "9. MVP" --> RF
  LED -- "10" --> CORE
  RF -. "11. rail outcome" .-> PAY
  PAY -. "12. order events" .-> PP
  PAY -. "13. status push" .-> CB
  PAY -. "14. first payment, MVP" .-> CUS
  classDef client fill:#E3F2FD,stroke:#1565C0,color:#16231F
  classDef host fill:#E8F5E9,stroke:#2E7D32,color:#16231F
  classDef engine fill:#E0F2F1,stroke:#00796B,stroke-width:2px,color:#16231F
  classDef external fill:#F3E5F5,stroke:#6A1B9A,color:#16231F
  classDef poc stroke-width:3px
  class GW,CB,BB client
  class PAY,LED,IAM,CUS host
  class PP engine
  class RF,CORE external
  class GW,CB,PP,PAY,LED poc
```

### 3.3 Internal transfer (POC) across services

Event-driven first (D-020): the command returns `202` after TX1, and the result reaches the PWA as a push. Every call to another service runs outside any database transaction (T-07). Retries belong to the engine only (T-08).

```mermaid
sequenceDiagram
  autonumber
  participant App as PWA
  participant GW as edge-gateway
  participant CB as customer-bff
  participant PP as payment-process
  participant PAY as payments
  participant LED as ledger
  participant CORE as mock core
  App->>GW: POST /v1/transfers, SGD 200.00, Idempotency-Key k1
  GW->>CB: route allowed, token verified
  CB->>PP: POST /process/v1/payments, INTERNAL_TRANSFER_SG, key k1
  rect rgb(232,245,233)
    Note over PP: TX1: case (tenant, k1), mint paymentId and UETR, rule pay-limits returns the daily limit, outbox
  end
  PP-->>CB: 202, Location /process/v1/payments/{id}
  CB-->>App: 202, Location /v1/transfers/{id}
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
  PAY--)CB: payments.order.completed.v1 or rejected.v1 on Kafka
  CB--)App: server-sent event, then GET /v1/transfers/{id} as fallback
```

### 3.4 PayNow (MVP) across services

The rail is an async wait state: no thread and no connection is held while FAST answers. A timeout leads to a status enquiry, never a resend (PAY-R-020). Compensation runs in reverse order.

```mermaid
sequenceDiagram
  autonumber
  participant App as PWA
  participant CB as customer-bff
  participant IAM as iam
  participant PP as payment-process
  participant PAY as payments
  participant LED as ledger
  participant RF as rail-fast
  participant FAST as FAST simulator
  App->>CB: POST /v1/proxy-lookups, mobile in body
  CB->>PAY: POST /api/v1/proxy-lookups
  PAY->>RF: POST /rail/v1/proxy-lookups
  RF-->>PAY: masked name BEN L**
  PAY-->>CB: masked name
  CB-->>App: show BEN L** before review
  App->>CB: POST /v1/transfers, SG_PAYNOW_OUT, SGD 500.00, key k1
  CB->>PP: POST /process/v1/payments, key k1
  rect rgb(232,245,233)
    Note over PP: TX1: case, UETR, rules pay-limits, pay-step-up: new payee, step-up required
  end
  PP-->>CB: 202, PENDING_APPROVAL, step-up needed
  PP->>PAY: POST /api/v1/payment-orders, key = job id
  PAY-->>PP: 201 INITIATED, counters reserved
  CB->>IAM: POST /api/v1/step-up-challenges, amount and payee hash
  App->>CB: passkey assertion
  CB->>IAM: POST /api/v1/step-up-challenges/{id}:verify
  IAM-->>CB: step-up token
  CB->>PP: POST /process/v1/payments/{id}:authorise, step-up token, key k2
  rect rgb(232,245,233)
    Note over PP: TX2: verify token binding, correlate message, cancel 300 s timer
  end
  PP->>LED: POST /api/v1/holds, key = job id
  LED-->>PP: 201 holdId, core hold placed
  rect rgb(232,245,233)
    Note over PP: TX3: rules pay-rail-selection, pay-fee-fx: FAST, arm 20 s timer
  end
  PP->>PAY: POST /api/v1/payment-orders/{id}:execute, key = job id
  PAY->>RF: POST /rail/v1/credit-transfers, canonical command, UETR
  RF->>FAST: pacs.008
  RF-->>PAY: 202 SENT
  PAY-->>PP: 202 SENT
  Note over PP,FAST: async wait state, nothing held
  alt pacs.002 accepted
    FAST--)RF: pacs.002 ACSC
    RF--)PAY: rail.credit-transfer.accepted.v1
    PAY--)PP: payments.order.accepted.v1
    rect rgb(232,245,233)
      Note over PP: TX4: correlate, cancel timer
    end
    PP->>LED: POST /api/v1/holds/{holdId}:capture, key = job id
    LED-->>PP: 201 journalId, core-synced
    PP->>PAY: POST /api/v1/payment-orders/{id}:complete
  else rejected, or timer then pacs.028 says rejected
    rect rgb(255,235,238)
      Note over PP: TX4: execute failed, start compensation in reverse order
    end
    PP->>LED: POST /api/v1/holds/{holdId}:release, key = compensation job id
    PP->>PAY: POST /api/v1/payment-orders/{id}:fail, counters released
  end
  PAY--)CB: payments.order.completed.v1 or failed.v1
  CB--)App: push: paid, or your money was not moved
```

## 4. Why each split exists

| Service | Independent deployability | Data ownership | Change cadence | Scaling | Security boundary |
|---|---|---|---|---|---|
| `edge-gateway` | Bank operations change routes and limits by Helm values | None | Rare | Horizontal, stateless | The only service in the DMZ |
| `customer-bff` | Released with the PWA | None (TTL step state) | Fastest: every screen change | Follows channel traffic | Holds the user session; never sees another channel |
| `backoffice-bff` | Released with the back-office UI | None | Fast | Small | Internal ingress only; operator scopes |
| `payment-process` | Process and rule changes ship as definitions under maker-checker, without redeploying System | Engine and case tables | Configuration daily, code rarely | The capacity hotspot (overview section 8): its own database | Runs the decisions the audit trail relies on |
| `payments` | Owns the order lifecycle every journey uses | Orders, types, billers, counters, controls | Medium | One transaction per step | Money state |
| `ledger` | Core sync and the operating model change per bank | Holds, journals, core sync | Slow, per core | Hot GL accounts at 10x (section 5) | Only path to the core |
| `iam` | Follows the bank's authentication policy and Keycloak upgrades | Step-up challenges | Per regulation | Small | Credentials and transaction signing |
| `customer` | Party data changes with onboarding later | Party and payees (personal data) | Medium | Small | Personal data under PDPA and banking secrecy, kept out of the money services |
| `rail-fast` | Certified per scheme, released on the scheme's calendar | Message log | Per scheme release | Rail throughput | Egress to the scheme network, mTLS, its own zone |

### 4.1 Candidate splits rejected

| Candidate | Rejected because |
|---|---|
| `payment-order` and `payment-execution` as two services | One aggregate and one transaction; the split adds a saga for no scaling gain (D-035) |
| A `limits` service | The limit decision is a rule, and the counter must reserve in the same transaction as the order; a remote call per payment adds a failure mode |
| A `payment-config` or `payment-type` service | `payments` owns the registry and its maker-checker (D-037); the process keeps a read model |
| A `biller` adapter or biller directory service | In the MVP billers are HORUS records with maker-checker, paid over FAST to the collection account (business flows 1.3). An adapter returns only when an external biller aggregator is connected |
| A separate PayNow directory adapter | PayNow is an overlay on FAST; one adapter per rail family (D-035) |
| A Java core adapter in front of the mock core | The mock implements the core adapter API itself; a pass-through would be code with no behaviour. The first real core gets its adapter (D-009) |
| `notification` in the MVP | The only MVP alert is a Web Push of the payment outcome, which `customer-bff` already sends from the event. SMS and email, templates and delivery logs arrive with `notification` later. Decision 3 in the brief |
| `reconciliation` in the MVP | No MVP feature needs it: the demo resolves failures by compensation. It joins with UNKNOWN resolution and scheme reports after the MVP |
| Process Engine or Rule Engine as servers | ADR-0003: embedded libraries, no extra hop, decisions in the step transaction |
| Cockpit as a service | It reads engine tables, which only `payment-process` may read |
| Ledger split into accounts, journals and core sync | One transaction holds a journal, its lines and its sync state |
| `customer` split into party and payees | Same personal data, same owner, small |
| Step-up inside `customer-bff` | The step-up token is a credential `payment-process` trusts; it must come from a System service with its own keys, not from the channel |
| Payees inside `payments` | Payees are personal data with their own lifecycle and later feed onboarding; keeping them out of the money service keeps PDPA scope small |
| A BFF per device form factor | One codebase builds web and PWA (D-028) |

### 4.2 Clarification of T-01 for maker-checker on configuration

T-01 sends every command that waits for a person to the Process layer. A maker-checker on one configuration record (a biller, a payment-type version, a payment block) is two short commands on one aggregate, `:submit` and `:approve`, with the four-eyes check inside `payments`. It is state on the aggregate, not a journey, so `backoffice-bff` calls `payments` for these. Rule changes such as a limit (DBK-F-015) go to the Rule Engine's maker-checker in `payment-process`. A configuration change that touches several services would be a process.

## 5. Numbers

The POC and MVP are not about production (D-011). These numbers check that nine services do not create a bottleneck the demo would hit, and show where 10x would hurt first.

| Item | Estimate |
|---|---|
| Synchronous hops for one internal transfer | 1 to the edge, 1 to the BFF, 1 to Process before `202`; then 6 step calls (create, hold, core hold, capture, core post, complete) off the user path |
| First response (`202`) p99 budget | edge 5 ms + BFF 10 ms + Process TX1 with one rule 30 ms + network 3 x 2 ms = about 51 ms, under a 100 ms target [ASSUMPTION] |
| End-to-end internal transfer | 6 step calls x (p99 20 ms + core 300 ms for the 2 core calls) = about 0.8 s, inside the 2 s push target of DBK-F-004 |
| Database transactions per payment | Process 3 to 5, `payments` 2 to 3, `ledger` 2 |
| At 100 payments a second (10x a busy demo bank [ASSUMPTION]) | Process 500 TX/s x 5 ms = 2.5 busy connections on average; a pool of 20 covers p99 bursts of 8x. `payments` and `ledger` about 250 TX/s each. Core: 200 calls/s, the real limit to measure per core (ADR-0004) |
| Kafka | About 10 events per payment, 1,000 events/s at 100 payments a second, well within one 3-broker cluster |
| Pods for the MVP demo | 9 services x 1 replica, plus PostgreSQL, Kafka, Redis, Keycloak, schema registry and 2 mock servers: 16 containers on one laptop or one small node |

## 6. Repository and skeleton alignment

| Service | Folder | Scaffold kind (D-024) | In the build skeleton (issue #6) |
|---|---|---|---|
| `edge-gateway` | `platform/edge-gateway` | `edge` | Not yet: kind `edge` is not scaffolded |
| `customer-bff` | `experience/customer-bff` | `bff` | Yes |
| `payment-process` | `process/payment-process` | `process` | Yes |
| `payments` | `services/payments` | `domain` | Yes |
| `ledger` | `services/ledger` | `domain` | Yes; this page places it in this repository (decision 2 in the brief) |
| mock core | `libs/adapter-sdk/mock-servers/core` | mock server | Yes |
| `backoffice-bff`, `iam`, `customer` | `experience/backoffice-bff`, `services/iam`, `services/customer` | `bff`, `domain`, `domain` | MVP |
| `rail-fast` | `adapters/rail-fast` | `adapter` | MVP |

Overview section 7 says the Ledger, Customer, IAM and Notification come from the platform release line. Those platform products have documents but no code yet, so the POC cannot consume them as images. This catalogue therefore builds `ledger`, `customer` and `iam` here, as folders that can move to their own repository later. Decision 2 in the brief asks the product owner to confirm.
