# Architecture overview

_Status: accepted for the points recorded in [decisions](../decisions.md) (product owner, 26 Nov 2026); other statements are recommendations. Companion documents: [payments-singapore.md](payments-singapore.md) (rails, regulation, variation matrix, posting scheme), [business-flows.md](../business-flows.md) (the three MVP use cases), and the ADRs [0001](../adr/0001-four-layer-api-architecture.md) to [0004](../adr/0004-sub-ledger-and-core-adapter.md). Amended on 8 Dec 2026 by [ADR-0008](../adr/0008-channel-stops-at-payment-hub.md) (D-076 to D-078): the digital channel stops at the bank's payment hub. Amended on 9 Dec 2026 by D-080 to D-083: the sub-ledger leaves the digital bank, stand-in is the bank's, and the payment flow is synchronous up to the hub's acknowledgement and event-driven after it ([payment flow design](payment-flow-design.md))._

**Direction.** HORUS Digital Bank is the digital layer for a licensed bank. It does not build a core bank. It integrates with the bank's core. The MVP demonstrates a few Singapore payment journeys on web and PWA. Payments follow one BIAN-aligned command standard and one configurable process, with variations resolved in the Rule Engine. The digital bank owns initiation, the customer's Payment Order and customer-side controls, and hands every payment to the bank's payment hub through one anti-corruption layer, `payment-hub-acl`; scheme connectivity, settlement, GL posting and reconciliation stay with the bank's hub and core (ADR-0008). Different cores and hubs plug in as backends of the two ACLs, `core-acl` and `payment-hub-acl` (D-079). The sub-ledger leaves the digital bank (D-080): `payments` keeps a thin register of hold references, idempotency keys and limit counters; the hub checks funds by default and a channel hold through `core-acl` is an optional tenant setting.

**Stages.** The POC is a quick, demoable proof with no Cucumber: an own-account transfer through all four layers on a mock core, no rail. The MVP adds proxy payment through PayNow and FAST (handed to the bank's payment hub, the `simulated` backend of `payment-hub-acl` in the MVP; ADR-0008, D-079) and bill payment, with Cucumber and Rest Assured, for happy cases and customer demos. Neither stage is about production. See the [roadmap](../roadmap.md).

## 1. The four layers

| Layer | What it is | HORUS form | Owns state | Example paths |
|---|---|---|---|---|
| 1. Edge | Thin reactive gateway: correlation id, trace, route allow-list, rate limit, optional envelope decryption, idempotency pre-check, breaker, deterministic rollout. No business logic | `platform/edge-gateway` (D-019) | None (cache only) | `/v1/**` per channel host |
| 2. Experience | One shell BFF per channel plus one BFF per isolated journey (D-049). Web and PWA first: `customer-bff` serves the PWA bundle, the session, accounts, payees, activity and Home; `payments-bff` serves money movement under `/v1/payments/**`, on the same origin through the edge. Shapes data for one channel, keeps short-lived state, no business rule, no database, never calls another BFF | `experience/<channel>-bff`, `experience/<journey>-bff` | Key-value session, step state and projections with a TTL | `POST /v1/payments`, `GET /v1/home` |
| 3. Process | Process services: every stateful or multi-step journey, payments first, as BPMN definitions on the Horus Process Engine, with Rule Engine decisions at every variation point, saga compensation (Process Engine compensation) and async wait states (Process Engine wait states). **This is where Horus BPM is proven in production** | `process/<area>-process`, e.g. `process/payment-process` | Process instances (`pre_*`), decisions (`rle_*`), case read model | `POST /process/v1/payments` |
| 4. System | Domain services that own banking state (MVP: Payments, Customer, IAM; the Ledger leaves the digital bank by D-080; later, D-013: Notification, Consent) and two anti-corruption layers (ACLs), `core-acl` and `payment-hub-acl`, each with one backend per core or hub family (D-079); the MVP uses their `simulated` backends. No rail adapters: schemes are the bank's hub (ADR-0008) | `services/*`, `adapters/*`, platform products | Own schema; system of record for its aggregates; the core stays the book of record for accounts and the GL | `POST /api/v1/holds`, `POST /api/v1/payment-orders` |

### 1.1 Rules

| Id | Rule |
|---|---|
| T-01 Who calls whom | Channel to edge to its own BFF only. A BFF calls the Process layer for anything stateful or multi-step: every payment, every command that waits for a person, a callback or the payment hub, or must compensate. A BFF calls the System layer directly only for queries (balances, beneficiaries, PayNow proxy lookup) and single-domain interactive steps (login, step-up challenge). Process calls System only. System calls System downward (business to foundation to adapter) and never calls up: it reports to Process through events and responses. Never BFF to BFF, never Process to Process synchronously (a sub-process is a call activity inside one service, or an event), never sideways between business domain services. |
| T-02 Edge exposure | The edge routes BFF paths only. Process and System paths return `404` at the edge. Channel routes allow `GET` and `POST` only. Back-office uses the internal ingress, not the public edge. |
| T-03 Auth | The edge validates the user token (cached JWKS). The BFF exchanges it per audience (RFC 8693, cached per subject and audience; D-021). Process forwards the end-user subject in the exchanged token and adds its own service identity. Every service validates again and authorises on its own resources; System never trusts filtering done above it. |
| T-04 Tenant | Tenant from the token only, in every layer. `tenant_id` leads every key and index in every Process and System table. `X-Channel` and `X-Device-Id` are headers; no country or bank in any URL. |
| T-05 Idempotency and ids | The app mints `Idempotency-Key` per user intent. The edge pre-checks it in cache only. The BFF requires and forwards it. Process uses it as the instance business key `(tenant, processKey, key)`, mints the end-to-end ids (section 3.4) in TX1, and calls System with the engine job id as key, so retries and compensations reuse keys. System is the source of truth: `(tenant_id, operation, key)` in its own transaction. |
| T-06 Events | Process and System publish through a transactional outbox to topics they own: one topic per product or aggregate, owned by its producer, named `<product>.events.v1` (D-031). Envelope is CloudEvents. Schemas live in a schema registry with compatibility rules, and a new topic version is created only for a breaking change. Contracts are AsyncAPI documents beside the OpenAPI. The partition key is `tenantId:aggregateId`. Channel activity is a derived stream, not a source topic. Process consumes System events to correlate wait states. System does not consume Process events. BFFs consume events only to push status and to keep their own channel projections, for example recent payments on Home (D-049). Nobody reads another product's tables. |
| T-07 Event-driven first (D-020) | Asynchronous and event-driven is the default for every state-changing command. A command returns `202 Accepted` with a status resource (`Location`) after it is durably recorded, and the outcome arrives as events and as a push (Web Push or server-sent events), with polling of the status resource as the fallback. This replaces the earlier rule that a command returned `201` if it finished within a sync budget. Synchronous calls are allowed only for queries (balances, beneficiaries, PayNow proxy lookup) and short interactive steps (login, step-up challenge). HTTP with timeouts on every sync hop. Hub execution and core calls are async wait states correlated by event, holding no thread or connection. No network call inside an open database transaction or row lock, in any layer. |
| T-08 Retries | Exactly one owner retries each hop: the Process Engine for its step calls, a System service for its own ACL and adapter calls, the app for user intents. The edge and BFF never retry; they trip breakers on transport errors only. Three layers each retrying three times would send 27 calls. |
| T-09 Errors | RFC 9457 problem details with stable error codes and `X-Correlation-Id` on every hop. A BFF passes a System or Process `code` through unchanged; it may rewrite `title` and `detail`. Zero PII in paths or query strings. |
| T-10 Login path | Decided, product owner, 26 Nov 2026 (D-026): no Process Engine instance per login. Login and step-up are interactive steps in BFF step state; the step-up decision is a governed Rule Engine decision inside IAM. The step-up a payment needs is a message the payment process waits for (section 2.3). |


## 2. Reference deployment: HORUS Digital Bank

### 2.1 Containers

The MVP is nine services, ten until `ledger` is removed (D-080; see the [service catalogue](service-catalogue.md)). Dashed borders mark services not yet built. Notification and the real backends of `core-acl` and `payment-hub-acl` are later (D-013) and are not drawn as MVP containers. Rails, settlement and reconciliation are the bank's payment hub, drawn as an external system (ADR-0008); the Ledger is drawn as retiring: D-080 drops it from the digital bank and its code is removed by a follow-up issue. The back office reaches `backoffice-bff` through the internal ingress, not the public edge (T-02).

![HORUS Digital Bank microservices architecture, MVP](diagrams/microservices-mvp.svg)

The Mermaid source below is the same topology in text form.

```mermaid
flowchart TB
  subgraph L1 ["1. Edge"]
    GW["edge-gateway<br/>Spring Cloud Gateway"]
  end
  subgraph L2 ["2. Experience"]
    CB["customer-bff<br/>serves PWA, session, Home"]
    PB["payments-bff<br/>money movement"]
    BB["backoffice-bff"]
  end
  subgraph L3 ["3. Process"]
    PP["payment-process<br/>Process and Rule Engine embedded"]
    PDB[("process PostgreSQL<br/>pre_*, rle_*, prc_*")]
  end
  subgraph L4 ["4. System"]
    PAY["payments<br/>order, execution, payment types"]
    LED["ledger<br/>retiring, D-080"]
    DOM["iam, customer"]
    RA["payment-hub-acl<br/>/hub/v1, backend: simulated"]
    CA["core-acl /core/v1<br/>backend: simulated (mock core today)"]
    SDB[("PostgreSQL per service")]
  end
  HUB["Bank payment hub<br/>external: schemes, settlement, GL"]
  K[("Kafka KRaft<br/>topic per product")]
  GW -- "1a. other /v1/**" --> CB
  GW -- "1b. /v1/payments/**" --> PB
  PB -- "2. payment commands" --> PP
  CB -- "3a. queries" --> DOM
  PB -- "3b. step-up" --> DOM
  BO["back-office web<br/>internal ingress"] --> BB
  BB -- "4. approvals, cases" --> PP
  PP -- "5. TX per step" --> PDB
  PP -- "6. step calls, key = job id" --> PAY & LED
  PAY -- "7. payment order, status query" --> RA
  RA -. "7a. simulated backend now, bank hub backend later" .-> HUB
  LED -- "8. balances, holds" --> CA
  PAY & LED -- "9. own schema" --> SDB
  PAY & LED -. "10. outbox events" .-> K
  K -. "11. correlate wait states" .-> PP
  classDef client fill:#E3F2FD,stroke:#1565C0,color:#16231F
  classDef host fill:#E8F5E9,stroke:#2E7D32,color:#16231F
  classDef engine fill:#E0F2F1,stroke:#00796B,stroke-width:2px,color:#16231F
  classDef db fill:#FFF8E1,stroke:#F9A825,color:#16231F
  classDef external fill:#F3E5F5,stroke:#6A1B9A,color:#16231F
  class GW,CB,PB,BB client
  class PAY,LED,DOM host
  class PP engine
  class RA,CA,HUB external
  class PDB,SDB,K db
```

### 2.2 Security zones

```mermaid
flowchart LR
  subgraph Public_Zone ["Public Zone"]
    App["PWA and web browser"]
  end
  subgraph DMZ_Zone ["Banking DMZ"]
    WAF["Enterprise WAF and load balancer"]
    GW["edge-gateway<br/>allow-list, rate limit, breaker"]
  end
  subgraph Internal_Zone ["Internal Trusted Zone"]
    BFF["Experience: BFFs"]
    PRC["Process: payment-process<br/>embedded engines"]
    SYS["System: payments, customer,<br/>IAM"]
    KC["IAM over Keycloak"]
    DB[("PostgreSQL per service")]
  end
  subgraph Core_Zone ["Core and External"]
    ADP["payment-hub-acl, core-acl,<br/>screening adapter; egress allow-list"]
    EXT["Bank payment hub, bank core,<br/>screening"]
  end
  subgraph Obs_Zone ["Observability"]
    OBS["OTLP, Prometheus, audit sink"]
  end
  App -- "1. HTTPS, Idempotency-Key, X-Device-Id" --> WAF
  WAF -- "2. client IP from WAF only" --> GW
  GW -- "3. verified token, BFF routes only" --> BFF
  BFF -- "4. exchanged token, commands" --> PRC
  BFF -- "5. exchanged token, queries, step-up" --> SYS
  PRC -- "6. step calls, job id as key" --> SYS
  SYS -- "7. own schema, one ACID TX" --> DB
  PRC -- "8. engine tables, TX per step" --> DB
  SYS -- "9. ACL calls, mTLS" --> ADP
  ADP -- "10. hub and core APIs" --> EXT
  BFF -. "11. JWKS, token exchange" .-> KC
  SYS -. "12. traces, metrics, audit" .-> OBS
  classDef client fill:#E3F2FD,stroke:#1565C0,color:#16231F
  classDef host fill:#E8F5E9,stroke:#2E7D32,color:#16231F
  classDef engine fill:#E0F2F1,stroke:#00796B,stroke-width:2px,color:#16231F
  classDef db fill:#FFF8E1,stroke:#F9A825,color:#16231F
  classDef external fill:#F3E5F5,stroke:#6A1B9A,color:#16231F
  classDef obs fill:#ECEFF1,stroke:#546E7A,color:#16231F
  class App client
  class WAF,GW,BFF,SYS,KC host
  class PRC engine
  class DB db
  class ADP,EXT external
  class OBS obs
  style Public_Zone fill:none,stroke:#9E9E9E,stroke-dasharray:5 5
  style DMZ_Zone fill:none,stroke:#EF6C00,stroke-dasharray:5 5
  style Internal_Zone fill:none,stroke:#1565C0,stroke-dasharray:5 5
  style Core_Zone fill:none,stroke:#6A1B9A,stroke-dasharray:5 5
  style Obs_Zone fill:none,stroke:#546E7A,stroke-dasharray:5 5
```

Zone checks: no DMZ route to any Process or System path or database; Process has no egress beyond System; egress to the core and the payment hub only through `core-acl` and `payment-hub-acl`, and to screening providers only through adapters, all on an allow-list; HORUS never connects to a scheme; back-office has no public route.

### 2.3 Sequence: PayNow transfer across the four layers

Journey 1 of the MVP (operating model E, the core holds the balance), showing limits, step-up, the earmark, the hand-off to the bank's payment hub and status from the hub, with compensation on a hub reject (ADR-0008). A timeout is ambiguous because the hub may have settled the payment, so the process queries the hub's status before it compensates and never resubmits. By default the hub checks funds at execution (pattern A, D-080); a channel hold placed by `payments` through `core-acl` (pattern B) is an optional tenant setting for orders that wait. The diagram shows pattern B. Calls are synchronous up to the hub's acknowledgement and events after it (D-082); every submission carries `validUntil` (D-083). The full set of flows, events and timeouts is in the [payment flow design](payment-flow-design.md).

```mermaid
sequenceDiagram
  autonumber
  participant App as PWA
  participant GW as edge-gateway
  participant BFF as payments-bff
  participant IAM as IAM
  participant PP as payment-process
  participant PAY as payments
  participant ER as optional hold (payments register, core-acl)
  participant HA as payment-hub-acl
  participant HUB as Bank payment hub
  App->>GW: POST /v1/payments, PayNow proxy, SGD 500.00, key k1
  GW->>BFF: prefix /v1/payments/**, token verified
  BFF->>PP: POST /process/v1/payments, type SG_PAYNOW_OUT, key k1
  rect rgb(232,245,233)
    Note over PP: TX1: start payment-order (tenant, k1), mint UETR, rules pay-scam-signals, pay-limits, pay-cooling-off, pay-step-up: new payee, step-up required
  end
  PP-->>BFF: 202, paymentId, PENDING_AUTH
  BFF-->>App: 202, step-up challenge bound to amount and payee
  PP->>PAY: POST /payment-orders, pain.001 shape, decisions so far, key = step key, no TX open
  PAY-->>PP: 201 INITIATED, limit counters reserved
  App->>BFF: POST /v1/payments/{id}/step-up-challenges, passkey assertion
  BFF->>IAM: verify assertion (single-domain interactive step)
  IAM-->>BFF: step-up token
  BFF->>PP: POST /process/v1/payments/{id}:authorise, key k2
  rect rgb(232,245,233)
    Note over PP: TX2: correlate step-up message, cancel 5 min timer, claim earmark
  end
  PP->>ER: earmark SGD 500.00, key = step key, outside any TX
  ER-->>PP: core hold reference, AUTHORISED
  rect rgb(232,245,233)
    Note over PP: TX3: rule pay-hub-routing picks the service level INSTANT, claim submit, arm status timer
  end
  PP->>PAY: POST /payment-orders/{id}:submit, key = step key
  PAY->>HA: POST /hub/v1/payment-orders, Idempotency-Key = paymentId, UETR, validUntil
  HA->>HUB: hub-native order
  HUB-->>HA: accepted (ACCP)
  PAY-->>PP: 202 ROUTED
  Note over PP: async wait state: no thread, no connection held
  alt hub settles
    HUB--)HA: ACSC
    HA--)PAY: payment-hub.payment.settled.v1
    PAY--)PP: payments.order.settled.v1
    rect rgb(232,245,233)
      Note over PP: TX4: SETTLED, rule pay-notification, real-time alert, outbox. Debit, scheme message and GL are the hub's and core's
    end
  else hub rejects, or the timer fires and the status query returns rejected
    rect rgb(255,235,238)
      Note over PP: TX4: submission failed, claim compensations in reverse order
    end
    PP->>ER: release earmark, key = compensation step key
    PP->>PAY: POST /payment-orders/{id}:fail, releases limit counters
    rect rgb(255,235,238)
      Note over PP: TX5: FAILED, compensated, outbox
    end
    Note over PP: no answer after the profile's status queries: UNKNOWN, hold kept; not found after validUntil fails safely (D-083), otherwise status matching with the hub resolves
  end
  PP--)BFF: status event, BFF pushes to the PWA
```

## 3. Payments on the Process layer

### 3.1 Decomposition along BIAN service domains

`payments-singapore.md` section 3 maps the BIAN service domains to responsibilities. This section decides which of them become deployables.

| BIAN service domain (names to verify) | HORUS home | Layer | Deployable |
|---|---|---|---|
| Payment Initiation | Command API of `payment-process` (`POST /process/v1/payments`); the BFF maps the PWA form to it. File and partner initiation (pain.001 upload) later in an `experience/payment-initiation` facade | Process, Experience | Part of `payment-process`; facade later |
| Payment Order; Direct Debit Mandate, Standing Order | `payments`: order aggregate and lifecycle (lifecycle in `payments-singapore.md` section 3), limit counters, payment-type registry, mandates, standing orders | System | Yes, `services/payments` |
| Payment Execution | Driven by the `payment-order` process; execution records (sent, status, accepted, returned) are a module of `payments` | Process, System | Module of `payments` |
| Payment Rail Operations, Correspondent Bank Operations | The bank's payment hub (ADR-0008). HORUS holds one ACL, `payment-hub-acl`, behind `PaymentHubPort` (submit, status, cancel, recall request, proxy lookup, FX quote, availability) | System, ACL | Yes, `adapters/payment-hub-acl` with one backend per hub family; the schemes are not HORUS deployables |
| Party Reference Data Directory | PayNow proxy lookup through `payment-hub-acl` (a query the BFF may call); payees in Customer | System | No new service |
| Financial Message Analysis, Fraud Detection, Regulatory Compliance | `pay-screening` and `pay-scam-signals` in the process, external screening and fraud providers through adapters, compliance review as a user task | Process, adapter | Adapter per provider |
| Party Authentication | IAM: step-up and transaction signing | System | Exists, platform release line |
| Customer Position, Position Keeping | The core. The digital bank reads balances through `core-acl`; `payments` places optional channel holds through it and keeps a thin register (D-080); no sub-ledger | System | No; a module of `payments` |
| Financial Accounting, Account Reconciliation | The bank's hub and core. The digital bank keeps status matching with the hub (every order has one final hub status by T+1), with breaks as operations user tasks | System | No; a module of `payments` |

Independent deployability holds: `payment-process`, `payments`, `payment-hub-acl` and `core-acl` each have their own API, schema (ACLs: message log only), image, chart and semver. Order and execution are modules of one hexagonal service because they share one aggregate and one transaction; splitting them adds a saga for no scaling gain. The payment-hub ACL is a separate deployable because it sits in the egress zone with its own mTLS identity and changes per hub vendor (ADR-0008, amending D-035).

### 3.2 One configurable process, variation in the Rule Engine

The canonical process `payment-order` has ten stages plus compensation and serves all thirteen payment types in the variation matrix. The architecture keeps one stage model and writes each stage once, as a shared BPMN sub-process. **Decided for the MVP (D-036, product owner, 26 Nov 2026):** one `payment-order` definition, the single outbound credit transfer family, covers all three MVP use cases (internal transfer, proxy payment, bill payment). Its stages are written as reusable sub-processes from the start. The split into the four families below is deferred until batch, mandate or inbound types arrive, because those differ in shape (fan-out, a mandate check, no initiation or reserve), not only in rule outcomes. The diagram shows that later target; in the MVP only `payment-order` exists.

```mermaid
flowchart LR
  F1["payment-order<br/>single outbound: PayNow, FAST, MEPS+,<br/>SWIFT, cross-border, scheduled"]
  F2["payment-order-batch<br/>GIRO credit batch"]
  F3["payment-order-mandate<br/>direct debit under a mandate"]
  F4["payment-order-inbound<br/>reduced to hub credit advices<br/>and returns (ADR-0008)"]
  ST["Shared stage sub-processes<br/>validate, screen, authorise, reserve,<br/>route, execute, post, notify, compensate"]
  RS["Rule sets per variation point<br/>pay-hub-routing, pay-limits, pay-step-up,<br/>pay-screening, pay-fee-fx and others"]
  PT["Payment-type records<br/>13 types, maker-checker"]
  F1 -- "1. call activity" --> ST
  F2 -- "2. call activity per stage" --> ST
  F3 -- "3. call activity" --> ST
  F4 -- "4. call activity" --> ST
  ST -- "5. businessRuleTask" --> RS
  PT -. "6. selects family and rule sets" .-> F1 & F2 & F3 & F4
  classDef host fill:#E8F5E9,stroke:#2E7D32,color:#16231F
  classDef engine fill:#E0F2F1,stroke:#00796B,stroke-width:2px,color:#16231F
  classDef db fill:#FFF8E1,stroke:#F9A825,color:#16231F
  class F1,F2,F3,F4,ST engine
  class RS engine
  class PT db
```

Every variation point is a Rule Engine decision taken at its stage, inside the step transaction, with its rule set version written to the decision log:

| Stage | Variation | Rule set | BPMN mechanism |
|---|---|---|---|
| 2 Validate and enrich | value date, calendar | `pay-cutoff-value-date` | gateway, timer to value date |
| 3 Screen | which screenings apply, thresholds, review needed | `pay-screening`, `pay-scam-signals` | inclusive gateway; user task for a possible hit |
| 4 Authorise | limits, cooling-off, step-up, approvers | `pay-limits`, `pay-cooling-off`, `pay-step-up`, `pay-approval-matrix` | gateway; message catch for step-up; maker-checker user task |
| 6 Route | on-us or hub, hub service level, fee and FX quote shown to the customer (ADR-0008; the hub chooses the scheme) | `pay-hub-routing` (was `pay-rail-selection`), `pay-fee-fx`, `pay-cutoff-value-date` | variable read by submit; timer after cut-off |
| 8 Settle and post | none in the digital bank: settlement and posting are the hub's and core's (ADR-0008) | none | message catch on hub status |
| 9 Notify | alert thresholds and channels | `pay-notification` | inclusive gateway |
| 10 and compensate | apply hub return, recall request, refund handling | `pay-return-handling` | event sub-process |

A new payment type in an existing family therefore needs no code and no BPMN, only configuration: a payment-type record plus rule rows, each through maker-checker. A limit change is a rule change only and takes effect for new payments without a deploy.

### 3.3 Payment-type configuration

`payments` owns the payment-type registry. `payment-process` keeps a local read model of it, fed by `payments.payment-type.activated.v1` (Process may consume System events), so TX1 resolves the type inside its own transaction. `create-order` then confirms the type version was active when the instance started.

```sql
CREATE TABLE pay_payment_type (
  tenant_id        TEXT        NOT NULL,
  code             TEXT        NOT NULL,          -- e.g. SG_PAYNOW_OUT, one of the 13 types in the variation matrix
  version          INT         NOT NULL,
  status           TEXT        NOT NULL CHECK (status IN ('DRAFT','PENDING_APPROVAL','ACTIVE','SUPERSEDED','RETIRED')),
  process_key      TEXT        NOT NULL,          -- payment-order, payment-order-batch, -mandate, -inbound
  process_version  INT         NOT NULL,          -- informative only; ADR-0007 D5: bind by process_key, the engine retires pinned versions
  rule_sets        JSONB       NOT NULL,          -- stage -> rule set name; versions resolve at evaluation and are logged
  parameters       JSONB       NOT NULL,          -- currencies, min and max Money, channels, purpose codes, ISO profile, history level
  maker_id         TEXT        NOT NULL,
  checker_id       TEXT,
  activated_at     TIMESTAMPTZ,
  superseded_at    TIMESTAMPTZ,
  PRIMARY KEY (tenant_id, code, version),
  CHECK (checker_id IS NULL OR checker_id <> maker_id)
);
CREATE UNIQUE INDEX pay_payment_type_one_active ON pay_payment_type (tenant_id, code) WHERE status = 'ACTIVE';
```

| From | Command | Guard | To | Event |
|---|---|---|---|---|
| DRAFT | `:submit` | schema valid; process version and rule sets published | PENDING_APPROVAL | `payments.payment-type.submitted.v1` |
| PENDING_APPROVAL | `:approve` | checker is not the maker | ACTIVE; previous ACTIVE becomes SUPERSEDED | `payments.payment-type.activated.v1` |
| PENDING_APPROVAL | `:reject` | checker is not the maker | DRAFT | `payments.payment-type.rejected.v1` |
| ACTIVE | `:retire` | maker-checker | RETIRED | `payments.payment-type.retired.v1` |

```mermaid
stateDiagram-v2
  [*] --> DRAFT
  DRAFT --> PENDING_APPROVAL: submit
  PENDING_APPROVAL --> ACTIVE: approve
  PENDING_APPROVAL --> DRAFT: reject
  ACTIVE --> SUPERSEDED: newer version approved
  ACTIVE --> RETIRED: retire
  SUPERSEDED --> [*]
  RETIRED --> [*]
```

Running instances finish on the type version and process version they started with. Binding by key, with the major version in subprocess keys, follows [ADR-0007](../adr/0007-reusable-payment-subprocesses-and-bank-adaptation.md) D5, because the engine retires an older definition version once a newer one is approved. A new version applies to new payments only, unless operations migrate waiting instances (Process Engine instance migration).

The payment order lifecycle (INITIATED to COMPLETED, with REJECTED, PENDING_REVIEW, BLOCKED, PENDING_APPROVAL, EXPIRED, RESERVED, SCHEDULED, SENT, FAILED, UNKNOWN and RETURNED) is the state diagram in `payments-singapore.md` section 3. The `payments` order aggregate implements it as written; the process drives every transition through a step call.

### 3.4 ISO 20022 as the canonical shape, ids and events

- **Canonical internal model.** The initiation command follows pain.001 semantics: debtor and account, creditor and account or proxy, instructed `Money`, requested execution date, purpose, remittance and end-to-end id. The execution command follows pacs.008 (settlement amount and date, charge bearer, UETR). Status follows pacs.002, status enquiry pacs.028, return pacs.004, and notification camt.054, with camt.053 for statements. Field names are ISO element meanings in readable camel case; there is no XML inside HORUS. The payment-hub ACL maps the model to the bank hub's API; scheme message profiles live in the hub (ADR-0008).
- **Public REST stays simple** (D-040). The `payments-bff` `POST /v1/payments` takes a payment type, a source account, a proxy or account, `Money` and a reference. Only the Process command is ISO-shaped.
- **Ids.** `Idempotency-Key` per user intent (from the app). `paymentId` is a ULID, the instance business id, minted in TX1. `endToEndId` is the customer reference or minted, at most 35 characters. `uetr` is a UUIDv4 minted in TX1 and carried in every command, event, posting, core reference and rail message. `instructionId` is per execution attempt, and step keys are engine job ids. One query on `uetr` traces a payment in every layer and in the cockpit.
- **Events.** Event names follow the stage table in `payments-singapore.md`: `payments.order.{initiated,validated,rejected,screened,screening-hold,blocked,authorised,funds-reserved,routed,sent,accepted,status-unknown,posted,core-synced,core-sync-failed,notified,returned,recall-requested,recall-answered,reconciled,compensated,compensation-failed}.v1`. `payments` publishes them because it owns the order aggregate. Each step call carries the decisions taken since the previous call, and `payments` emits the matching events in order in one outbox transaction, so no stage needs an extra call. Other publishers: `payment-process.instance.{started,incident-opened,migrated,ended}.v1`, `payments.payment-type.*.v1`, `payments.hold.{placed,released,consumed}.v1` (replace `ledger.*`, dropped with the ledger by D-080), and the hub ACL's `payment-hub.payment.{acknowledged,accepted,pending,sent,settled,rejected,returned}.v1`, `payment-hub.recall.answered.v1`, `payment-hub.credit.received.v1` (ADR-0008). `reconciliation.*` is dropped; `posted`, `core-synced`, `core-sync-failed` and `reconciled` order events are under review, and `routed`, `settled`, `signed`, `hub-pending` are added with the ADR-0008 lifecycle and D-082. Every payment topic is keyed `tenantId:paymentId`; the catalogue is in the [payment flow design](payment-flow-design.md) section 5. All use the ADR-0004 envelope with `uetr` in every payment event. The terminal events `payments.order.completed.v1` and `payments.order.failed.v1` carry the outcome that `payments-bff` pushes (ADR-0005).

## 4. Sub-ledger and core integration

> **Superseded for the digital bank (9 Dec 2026, D-080 and D-081, deciding [ADR-0008](../adr/0008-channel-stops-at-payment-hub.md) Q1 and Q3).** Settlement, rail clearing, suspense, fee and FX legs, GL batches (D-038) and the three reconciliation matches belong to the bank's payment hub and core, not to the digital bank. The rest of this section describes the Ledger as designed on 26 Nov 2026 and is kept only for model F and the later Payment Hub accelerator. Decided: drop the double-entry sub-ledger; keep a thin register in `payments` (core hold references with our idempotency keys, limit usage, Money Lock requests with the core lien reference; no balances, no postings); the hub checks funds by default (pattern A) and a channel hold through `core-acl` is an optional tenant setting (pattern B); Money Lock is a core lien; stand-in during close of business is the bank's, in the core or hub (D-081, superseding D-061). The core port becomes the `core-acl` contract `/core/v1` (account read; holds place, query by reference, release), called by `payments`, never by the process.

The core is the **book of record** for customer accounts and the statutory GL. The HORUS Ledger is the **sub-ledger of record for the digital layer** (ADR-0004). each tenant runs one of two operating models, set in the Ledger:

- **Model E, existing bank (the MVP).** The core owns balances, available balance and holds, because branches, cards and batch debit the same account. The Ledger mirrors each earmark and posts payment-level legs, rail clearing, suspense, fees and FX detail, each mapped to a core GL code.
- **Model F, fintech on a partner bank.** The Ledger owns customer balances and holds, and the partner bank holds the pooled safeguarding account. A daily control checks that customer balances stay at or below the safeguarded amount.

The core port sits **behind the Ledger, not the process**. `payment-process` asks the Ledger to reserve, capture or release. The Ledger decides by operating model and core capability whether that means a core hold and post (model E) or its own (model F). This keeps the process core-agnostic: it never calls `core-acl` itself.

```mermaid
flowchart LR
  subgraph Ledger ["Ledger (System)"]
    UC["position keeping and core sync<br/>model E or F per tenant"]
    PORT["CorePort<br/>12 capabilities"]
  end
  subgraph Adapters ["core-acl backends, selected per bank profile"]
    CA1["t24"]
    CA2["finacle"]
    CA3["other core family"]
    MOCK["simulated<br/>COB and old-core modes"]
  end
  CORE["Bank core<br/>book of record"]
  REC["reconciliation"]
  UC -- "1. hold, post, reverse, query" --> PORT
  CA1 -. "2. implements" .-> PORT
  CA2 -. "2. implements" .-> PORT
  CA3 -. "2. implements" .-> PORT
  MOCK -. "2. implements" .-> PORT
  CA1 & CA2 & CA3 -- "3. core published interfaces" --> CORE
  REC -- "4. posting feed, statements" --> PORT
  classDef host fill:#E8F5E9,stroke:#2E7D32,color:#16231F
  classDef external fill:#F3E5F5,stroke:#6A1B9A,color:#16231F
  class UC,PORT,REC host
  class CA1,CA2,CA3,MOCK,CORE external
```

**Core port.** The minimum set is twelve capabilities, and every `core-acl` backend passes the same contract tests in `libs/adapter-sdk`:

1. `getAccount`
2. `getAvailableBalance`
3. `placeHold`
4. `amendHold`
5. `releaseHold`
6. `postTransfer` with hold reference, value date and key
7. `reversePosting`
8. `queryPosting` by key, used after a timeout
9. `getBusinessDate` and the holiday calendar
10. `availability` (online, COB, stand-in)
11. `postGlBatch`
12. Posting feed or statement extract, with account block and closure events

`getCustomer` is an optional thirteenth capability; the digital layer's party view stays in Customer. Each backend declares capability flags (`holds`, `idempotentPost`, `onlineGlPost`, `cobWindow`; the capability matrix of ADR-0008) and meets a p99 of at most 300 ms on the instant path [ASSUMPTION].

**Sync pattern (D-038).** In model E, customer legs go to the core per transaction: the hold at reserve and `postTransfer` at capture. Other channels spend the same balance, so these legs cannot wait. GL legs for internal accounts go by micro-batch, one `postGlBatch` per FAST cycle or every 15 minutes [ASSUMPTION], and an end-of-day control journal and control totals follow. At 10x, netting cuts the GL calls from 500 per second to a few per cycle. End-of-day-only sync is rejected for customer legs in model E.

| Failure | Behaviour |
|---|---|
| Core down or in close of business | `availability` reports COB. The Ledger stands in on its shadow available balance (last core available minus stand-in earmarks), up to a stand-in limit per tenant. The default limit is zero: no stand-in, and the payment fails safe at reserve. Stand-in postings go to suspense flagged `core-sync-pending` and catch up in commit order with the same keys |
| Partial post | Backends post one balanced voucher where the core allows. Otherwise each leg carries `externalRef = journalId:leg`, accepted legs are reversed, and the journal goes to `core-sync-failed` with a reconciliation break |
| Duplicate after a lost response | Every post carries a key. With `idempotentPost` off, `core-acl` calls `queryPosting` before posting again |
| Core rejects after the rail accepted | The rail is never unwound. The posting goes to suspense, retries continue with the same key, and an operations incident opens past the limit |

**Same process, different core.** `payment-process` calls only `payments` and the Ledger and never calls a core. A different core changes three things, all outside the process: the `core-acl` backend, its capability flags, and the account and GL mapping in the Ledger. Model E or F is a Ledger setting. The same definition and tests run against two `simulated` backend profiles.

**Reconciliation** is superseded for the digital bank (ADR-0008): the bank's hub reconciles against the schemes and statements, and the core GL against the hub. The digital bank keeps **status matching** in `payments`: every order has exactly one final hub status by T+1, at zero tolerance; breaks and `UNKNOWN` orders become operations user tasks. The three-match design below the line is kept for the Payment Hub accelerator: sub-ledger to core, sub-ledger to rail cycle reports, and sub-ledger to MAS camt.053.

## 5. Channels: web and PWA first

One React and TypeScript codebase (`channels/customer-web`) builds the web app and the installable PWA. A service worker caches the app shell, Web Push carries status, and no money action works offline. `customer-bff` serves the bundle and its API on one origin, so cookies, CSP and token handling need no CORS. The browser step-up instrument is a passkey (WebAuthn) bound to the device. Transaction signing binds amount and payee, as PAY-R-007 requires. React Native leaves the horizon (D-028). A native shell returns only if a market's device-security expectations require it; for Singapore token activation and SRF duties this is to be checked [VERIFY].

## 6. Service catalogue and stack choices

_Decided 27 Nov 2026 (D-049 to D-055): [service-catalogue.md](service-catalogue.md) ([ADR-0005](../adr/0005-service-catalogue.md)) is the exact list per stage (POC 6, MVP 10) and takes precedence over the table below, which is kept as background. API and contract rules: [api-design-principles.md](api-design-principles.md) ([ADR-0006](../adr/0006-api-design-and-contract-testing.md))._

| Service | Layer | Product folder | Status | Owns | Events |
|---|---|---|---|---|---|
| edge-gateway | Edge | `platform/edge-gateway` | new | none (rate-limit counters in a Redis-protocol store) | none |
| customer-bff | Experience | `experience/customer-bff` | new, POC | session and Home projection in Redis | none |
| payments-bff | Experience | `experience/payments-bff` | new, POC (D-049) | payment step state in Redis | none |
| backoffice-bff | Experience | `experience/backoffice-bff` | new | none | none |
| payment-process | Process | `process/payment-process` | new, MVP | `payment-order` instances, decisions, payment-type read model | `payment-process.*.v1` |
| onboarding, origination process | Process | `process/onboarding-process`, `process/origination-process` | after MVP | application instances | `*.v1` |
| payments | System | `services/payments` | planned, MVP | orders, executions, payment types, limit counters, mandates | `payments.*.v1` |
| Ledger | System | `services/ledger` (D-050) | built for the POC; leaves the digital bank (D-080), code removed by a follow-up issue | none after removal; holds move to the core, references to the `payments` register | none (`ledger.*.v1` dropped) |
| reconciliation | System | none in the digital bank | superseded by ADR-0008; the bank's hub reconciles; status matching is a module of `payments` | none | none |
| IAM, Customer, Notification | System | platform release line (see section 7) | exist | realms and users, party view and payees, deliveries | `*.v1` |
| `payment-hub-acl` | System, ACL | `adapters/payment-hub-acl`, backend `simulated`, then one backend per hub family; replaces the rail adapters (ADR-0008, D-079) | new, MVP `simulated` backend | message log | `payment-hub.*.v1` |
| `core-acl` | System, ACL | `adapters/core-acl`, backend `simulated` (the mock core stands in until the rename), then one backend per core family | new, MVP `simulated` backend | message log | none |

Libraries: `libs/adapter-sdk` (ports `PaymentHubPort` and `CorePort`, ISO-shaped canonical models, contract test kit, `simulated` backend profiles, one zero-dependency Node 22 mock server per external system) and `horus-commons` (D-034). Templates: `bff`, `process`, `domain`, `edge`, `adapter` (D-024). Where each item lives is in section 7.

**Standard stack choices, decided 26 Nov 2026.**

| Topic | Decision |
|---|---|
| Runtime (D-029) | Java 25 runtime and toolchain for services, libraries stay at `release 21`, Spring Boot 4.2.x (D-056) |
| Persistence (D-030) | `JdbcClient` plus Flyway for every service that moves money (Ledger, Payments, `payment-process`). CRUD services without money (Customer, back-office configuration, Notification content) may use JPA inside their persistence adapter. Flyway is mandatory everywhere. JPA is not deprecated; it is unsuited to money paths |
| Key-value store (D-027) | HORUS is Redis-protocol compatible. The bank chooses Redis or Valkey. The demo and compose use Redis. Docs name Valkey (BSD-3) as an equivalent option |
| Infrastructure principle | Use the widespread infrastructure: Kafka, Redis, PostgreSQL, so HORUS fits what banks already run. The permissive-licence rule governs code dependencies HORUS ships, not infrastructure the bank operates |
| Events (D-031) | One topic per product, CloudEvents, schema registry, AsyncAPI, key `tenantId:aggregateId`, outbox (T-06) |
| Shared libraries (D-034) | One `horus-commons` multi-module project, one version, one BOM. Small jars inside: `common-money`, `common-tenancy`, `common-security` (with the crypto envelope), `common-web`, `common-events`, `common-audit`, `common-archrules`; more are added as needed. No catch-all `common-utils`. `common-money` depends on the JDK only and is the sole non-JDK dependency allowed in domain code. The Rule Engine serves as the policy engine |
| Acceptance tests (D-032) | Cucumber, Rest Assured and Swagger Request Validator at level 3, scenarios tagged with rule-card ids, Serenity report, `TEST-PLAN.md` generated from tags. JUnit for levels 1 and 2, fakes over mocks for ports. Applies from the MVP |
| Mocks (D-033) | WireMock in CI (levels 2 and 3). One Node 22 mock server per external system in `libs/adapter-sdk`, with control API and seed. Failure scenarios from the variation matrix

**Hexagonal standard.** Every BFF, Process and System service uses the layout and ArchUnit rules HEX-01 to HEX-10 of ADR-0002. Only `adapter.out.rules`, `adapter.out.process` and `adapter.in.process` import `io.github.dhluong90.bpm..`. Money is `Money`, the tenant comes only from `TenantContextPort`, and no outbound call runs inside `@Transactional`. A Process service's `domain` holds the case model only. It calls System through `adapter.out.<system>` with the job id as key.

```mermaid
flowchart LR
  IN["adapter.in<br/>web, events, scheduler, process"] --> PIN["application.port.in"]
  PIN --> SVC["application.service<br/>transaction boundaries"]
  SVC --> DOM["domain<br/>Money, TenantId"]
  SVC --> POUT["application.port.out<br/>DecisionPort, ApprovalPort, CorePort, PaymentHubPort"]
  OUT["adapter.out<br/>persistence, kafka, system clients"] -. "implements" .-> POUT
  ENG["adapter.out.rules and process<br/>Horus engines"] -. "implements" .-> POUT
  classDef client fill:#E3F2FD,stroke:#1565C0,color:#16231F
  classDef host fill:#E8F5E9,stroke:#2E7D32,color:#16231F
  classDef engine fill:#E0F2F1,stroke:#00796B,stroke-width:2px,color:#16231F
  class IN client
  class PIN,SVC,DOM,POUT,OUT host
  class ENG engine
```

## 7. Repository layout

This repository holds the digital bank, including the Payments service and the `horus-commons` library (D-048). Each product folder has its own API, schema, image, chart and semver version.

| Folder | Holds | Kind |
|---|---|---|
| `experience/` | `customer-bff`, `payments-bff`, `backoffice-bff` | `bff` |
| `process/` | `payment-process` | `process` |
| `services/` | Domain services of the digital bank: `payments`, `customer`, `iam` (D-050); `ledger` until its removal (D-080) | `domain` |
| `adapters/` | `core-acl` and `payment-hub-acl`, each with a `simulated` backend and later one backend per core or hub family (ADR-0008, D-079), `biller` | `adapter` |
| `channels/` | `customer-web` (the PWA) | frontend |
| `libs/` | `horus-commons` (multi-module, BOM) and `adapter-sdk` (ports, contract test kit, and the Node 22 mock servers behind the `simulated` ACL backends) | library |
| `platform/` | `edge-gateway` | `edge` |
| `deploy/` | Docker Compose for the demo and the Helm charts | deployment |
| `docs/` | Architecture, ADRs, contracts, runbooks | documentation |

None of these folders exists yet; the first code arrives with the POC.

**Consumed, not copied.** _Decided 27 Nov 2026 (D-050): `ledger`, `customer` and `iam` are built in this repository, because the platform products have no code yet; the text below applies to Notification and to any product that later moves out._ The Ledger, Customer, IAM and Notification products keep their own release line and repository. The digital bank consumes them as versioned container images and Helm charts, and their client packages as versioned artifacts, and runs contract tests against them (recommended; the product owner confirms). The Process Engine and Rule Engine arrive as published packages (`io.github.dhluong90.bpm`). `horus-commons` is published from `libs/` here. Nothing depends on another product by source path.

```mermaid
flowchart LR
  subgraph ENG["Process Engine and Rule Engine"]
    E1["Published packages"]
  end
  subgraph PLAT["Platform products"]
    P1["Ledger, Customer, IAM, Notification<br/>images, charts, client packages"]
  end
  subgraph DBK["This repository"]
    D1["experience, process, services,<br/>adapters, channels, platform"]
    D2["libs: horus-commons, adapter-sdk"]
    D3["deploy and docs"]
  end
  E1 -- "1. versioned package" --> D1
  P1 -- "2. versioned image or package" --> D3
  D2 -- "3. versioned jars" --> D1
  classDef engine fill:#E0F2F1,stroke:#00796B,stroke-width:2px,color:#16231F
  classDef host fill:#E8F5E9,stroke:#2E7D32,color:#16231F
  classDef db fill:#FFF8E1,stroke:#F9A825,color:#16231F
  class E1 engine
  class P1 host
  class D1,D2,D3 db
```

## 8. Scale and failure notes

Production numbers are out of scope for the POC and MVP (decision D-011, D-041). Two facts shape the design now. Every payment runs as one process instance, including instant ones, with history level `audit` for straight-through types, so the Process database is the capacity hotspot and needs its own PostgreSQL with partitioned history. Each payment now makes one hub submission and a few status queries, plus a core earmark only where the tenant uses pattern B (ADR-0008), so hub and core capacity must be measured per bank before any production commitment. The MAS Technology Risk Management Guidelines treat the payment process as a critical system [VERIFY].

## 9. Decisions

Every architecture decision has an id in [decisions](../decisions.md).
