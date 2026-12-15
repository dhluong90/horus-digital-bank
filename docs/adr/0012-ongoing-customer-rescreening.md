# ADR-0012: Ongoing customer re-screening: `customer` owns the job, the case and the restrict API

- Status: Proposed (architecture design for the gap in the review of #495; the product owner accepts, and the banking domain expert confirms the defaults in "Decisions needed")
- Date: 2026-12-15
- Deciders: architecture (proposes), banking domain expert (control), security review (reviews the build), product owner (accepts)
- Scope: `services/customer` (schema `cus_rescreen_*`, `cus_screening_case`, `cus_control_change`; API `/api/v1/operator/...`; AsyncAPI `customer.restricted.v1`), `libs/adapter-sdk` (screening adapter additive endpoints and the mock), `process/payment-process` (eligibility recheck), `services/payments` (refuse on the customer facts), `deploy/keycloak` (role `compliance-operator`)
- Related: D-101 (operators, API only), D-103 (profile values), D-110 (own-account exemption), ADR-0008 (the channel stops at the payment hub), D-022 (downward calls only), D-031 (topics), D-107 (open enums), `docs/THREAT-MODEL.md` R-02

## Context

The review of #495 found that nothing in the platform ever sets a customer's `restricted` flag or `status = SUSPENDED` (`services/customer/src/main/resources/db/migration/V2__customer_parties.sql`; the only writers are seed data). Screening exists only per payment (`POST /screening/v1/screen`, `libs/adapter-sdk/api/screening-adapter.yaml`): it takes a payment counterparty name and has no link to a customer record. A customer who was clean at onboarding and appears on a sanctions or watch list next week is therefore never stopped.

This matters more since D-110. An own-account transfer skips name screening because "the customer was screened at onboarding and is under ongoing monitoring". The second half of that sentence is false today. `ScreeningService.isPlainOwnTransfer` (`process/payment-process/.../ScreeningService.java:84-97`) exempts only an `ACTIVE`, unrestricted customer, so the exemption is safe exactly when something sets those flags. This design supplies it. It is a hard gate for the M2 exit.

Facts about the code today that shape the design:

- `customer` owns `cus_party.status` and `cus_party.restricted`, serves them on `GET /api/v1/parties/{partyId}/payment-facts`, and has a transactional outbox on topic `customer.events.v1` (`cus_outbox`).
- `payment-process` reads those facts live on every payment start (`RestCustomerGateway`, rule set `pay-eligibility`: E1 refuses `restricted` with the generic `ACCOUNT_RESTRICTED`, and any non-`ACTIVE` status). There is no cache, so a flag takes effect on the next start.
- `payments` reads only `fullName` from the same facts (`RestCustomerDirectory.holderName`). It does not check `restricted` or `status` when it accepts an order. Enforcement therefore rests on one service.
- The operator pattern exists in `payments`: `OperatorSession` (customer-free token, operator client in `azp`, realm role, a person and not a service account) guards `/api/v1/operator/**`, and `BankLimitService` does propose, approve and reject with a different second person, one audit row and one outbox event per step in the same transaction.
- The screening ACL (`screening-adapter.yaml`) is stateless and payment-shaped. It has no list version and no batch.

## Options considered

### Who owns the job, the case and the restrict API

| Option | For | Against |
|---|---|---|
| A. `payment-process` owns re-screening | Already calls the screening ACL | It is the process layer: it would need the whole customer base, so it would read `customer`'s data or duplicate it. A control on customers would live in the payment path. Rejected |
| B. `customer` owns the job, the case and the API; screening is a port to the ACL (chosen) | Owns the party and both flags, so the flag change, the audit row and the event share one local transaction. No second copy of the customer base. Downward call to an adapter (D-022). One service fewer than C | Case handling is not strictly customer data. `customer` grows a module. Mitigated by a self-contained `screening` module under the hexagonal layout (ADR-0002) with its own tables, so it can be lifted into a `compliance` service later |
| C. New `compliance` service owns the job and the case, `customer` owns only the flag | Cleanest long-term boundary | Two writes across two services (case decision, then flag), so a saga or a callback for a one-bit change; the flag setter still needs an API in `customer`; an eleventh service and its image, chart and pipeline in M2. Deferred, not rejected |

Chosen: B. The decision to restrict stays a state change on the customer aggregate, which `customer` already guards. If a bank brings its own case tool, it replaces the case module behind the same restrict API.

### How the run is triggered

| Option | For | Against |
|---|---|---|
| 1. Poll `GET /screening/v1/lists` for list versions, plus a scheduled sweep (chosen) | Works with any provider that exposes a version; the same path serves demo and production; one lease-guarded scheduler | Detection delay up to the poll interval (default 15 minutes, profile value) |
| 2. Provider pushes a list-updated event | No delay | Not every bank gateway can; needs inbound auth and a queue. Later, as an extra trigger onto the same run use case |
| 3. A demo endpoint that starts a run | Trivial | Proves nothing about the real trigger. Kept only as the mock's `POST /control/list-update` that bumps a version, so option 1 is what runs |

### How a confirmed hit changes the customer

| Option | For | Against |
|---|---|---|
| i. The job sets the flag on a true hit | Fast | A name match is not an identity. Locks out innocent customers; no second pair of eyes (non-negotiable 4) |
| ii. An operator proposes, a different operator approves (chosen) | Maker-checker, audit, reuse of the `payments` pattern | Latency of human review; the case ageing is the control (see M2 and later) |

## Decision

1. **`customer` owns three things.** The re-screening run (job and watermark), the screening case, and the controls API that changes `restricted` and `status`. No other service writes `cus_party`. `payments` and `payment-process` only read the facts and react to the event. No shared database: all other services get the result by API (`payment-facts`) or event (`customer.restricted.v1`).
2. **A run screens the whole base against the current list versions.** One run is one row with a `run_id`, the trigger (`LIST_UPDATE`, `PERIODIC`, `MANUAL`), the **list versions it screened against**, a keyset cursor and counters. A run is resumable and sequential per tenant (a row lease with `FOR UPDATE SKIP LOCKED`, so replicas never double-run). Each page of parties is read in a short transaction; the call to the screening ACL happens with **no transaction and no lock open**; a hit is written with its case and outbox row in a second short transaction. Only hits are written, so a clear customer costs no write.
3. **A hit opens a case, never a flag.** Cases are de-duplicated on `(tenant, party, list, entry)` while open; a later run that sees the same match only advances `last_seen_run_id`. Every case keeps `run_id` and `list_versions` of the run that found it. A case is a compliance record, so it never carries the match detail into any customer-facing facts.
4. **Disposition is maker-checker.** An operator proposes one of `RESTRICT`, `SUSPEND`, `DISMISS` or (on an already restricted customer) `LIFT`. A different operator approves or rejects. The service, not the controller, refuses a self-approval. Approval, in one transaction: updates `cus_party`, writes an append-only audit row, writes the case transition, and writes the outbox row for `customer.restricted.v1` (or `customer.restriction-lifted.v1`). The API is idempotent on `Idempotency-Key` per tenant and operation, like every `customer` write.
5. **Operators reuse the `payments` session rule.** `OperatorSession` and `OperatorProperties` move to `horus-commons` (`common-web`) unchanged in behaviour, each service binding its own property prefix. `customer` binds `customer.operator` with the role `compliance-operator` and the client `customer-operator`. A `payments-operator` token does not open the case API and the reverse (least privilege: a limit-cap maker is not a sanctions officer). Seed: two users, `compliance-maker` and `compliance-checker`. The edge does not route `/api/v1/operator/**` (as for `payments`; `tools/smoke.sh` gets the same negative check).
6. **Reaction in other services is read live, then proactively where it is cheap.**
   - `payment-process` already refuses at start. M2 adds `pay-eligibility-v1` with `scope: RECHECK` in front of the hand-off to the hub (the same pattern as `pay-account-validation-v1` `RECHECK`), so an order that waited for a step-up or review when the flag was set is refused, with `ACCOUNT_RESTRICTED` and no tipping-off wording.
   - `payments` adds a check on `restricted` and `status` from `payment-facts` when it accepts an order, a proxy registration and a hold, fail closed on an unreadable answer. Today it relies on `payment-process` alone.
   - The D-110 exemption (`isPlainOwnTransfer`) needs no change: it already reads `status` and `restricted` per payment and screens on any doubt. An own-account transfer after a restrict is refused by eligibility before screening is reached, and `customer` also refuses `payee` and `proxy-ownership` writes for a restricted party.
   - `customer.restricted.v1` is consumed in M2 only for audit and the customer alert path (`payments-bff` already listens for payment events). Proactive cancel of in-flight orders by event, and cache invalidation, come with the first cache: none exists, so staleness is bounded by one in-flight call.
7. **Profile values, not constants** (D-103): poll interval, periodic sweep interval, page size, concurrency, which score is a hit (`rescreen.minScore`), whether a `POSSIBLE_HIT` opens a case or only a `TRUE_HIT`, case ageing alarm, and which of `RESTRICT` and `SUSPEND` the bank enables. Defaults are in "Decisions needed". Floors (a periodic sweep never disabled, interval at most 31 days) are validated at startup and in maker-checker.
8. **The screening adapter grows additively inside `/screening/v1`** (D-054): `GET /screening/v1/lists` and `POST /screening/v1/customer-screens`. The payment endpoint is untouched. The mock holds a list version and exposes `POST /control/list-update`.

### Component and boundaries

```mermaid
flowchart LR
  subgraph OPS["Operator zone"]
    OP["Operator<br/>compliance-maker / checker"]:::client
  end
  subgraph CUS["customer (System layer)"]
    CT["Operator controller<br/>OperatorSession"]:::host
    RS["Rescreen service<br/>run, cursor, lease"]:::host
    CS["Case and control service<br/>maker-checker, audit"]:::host
    DB[("cus_* tables<br/>party, case, run,<br/>control_change, audit, outbox")]:::db
  end
  SCR["screening ACL<br/>lists, customer-screens"]:::external
  K["Kafka<br/>customer.events.v1"]:::external
  PP["payment-process<br/>pay-eligibility RECHECK"]:::engine
  PAY["payments<br/>order, proxy, hold checks"]:::host
  OP -- "1 propose / approve" --> CT
  CT --> CS
  RS -- "2 poll lists, screen pages" --> SCR
  RS --> CS
  CS --> DB
  DB -- "3 outbox" --> K
  PP -- "4 payment-facts" --> CT
  PAY -- "5 payment-facts" --> CT
  K -. "6 restricted.v1" .-> PP
  classDef client fill:#E3F2FD,stroke:#1565C0,color:#16231F
  classDef host fill:#E8F5E9,stroke:#2E7D32,color:#16231F
  classDef engine fill:#E0F2F1,stroke:#00796B,stroke-width:2px,color:#16231F
  classDef db fill:#FFF8E1,stroke:#F9A825,color:#16231F
  classDef external fill:#F3E5F5,stroke:#6A1B9A,color:#16231F
```

### Sequence: list update to restricted customer

```mermaid
sequenceDiagram
  autonumber
  participant SCH as customer scheduler
  participant SCR as screening ACL
  participant CUS as customer
  participant DB as customer DB
  participant OPM as operator (maker)
  participant OPC as operator (checker)
  participant K as Kafka
  participant PP as payment-process
  SCH->>SCR: GET /screening/v1/lists
  SCR-->>SCH: OFAC_SDN v2026.12.15 (changed)
  rect rgb(255, 248, 225)
    SCH->>DB: insert run (run_id, list_versions), take lease
  end
  loop each page of 100 parties, no lock held
    SCH->>DB: read page after cursor
    SCH->>SCR: POST /screening/v1/customer-screens (Idempotency-Key run:party)
    SCR-->>SCH: results (hits only matter)
    rect rgb(255, 248, 225)
      SCH->>DB: case + run counters + cursor (one tx)
    end
  end
  OPM->>CUS: POST cases/{id}/proposals RESTRICT (Idempotency-Key)
  rect rgb(255, 248, 225)
    CUS->>DB: control_change PENDING + audit PROPOSED
  end
  OPC->>CUS: POST proposals/{id}/approve
  rect rgb(255, 248, 225)
    CUS->>DB: party.restricted = true, case RESTRICTED, audit APPROVED, outbox customer.restricted.v1
  end
  DB-->>K: outbox relay publishes
  PP->>CUS: next payment start: payment-facts restricted = true
  PP-->>PP: refuse ACCOUNT_RESTRICTED (generic)
```

### State of a case

```mermaid
stateDiagram-v2
  [*] --> OPEN: run finds a hit
  OPEN --> OPEN: later run sees same match (last_seen_run_id)
  OPEN --> PROPOSED: maker proposes RESTRICT, SUSPEND or DISMISS
  PROPOSED --> OPEN: checker rejects
  PROPOSED --> RESTRICTED: checker approves RESTRICT or SUSPEND
  PROPOSED --> DISMISSED: checker approves DISMISS
  RESTRICTED --> LIFT_PROPOSED: maker proposes LIFT
  LIFT_PROPOSED --> RESTRICTED: checker rejects
  LIFT_PROPOSED --> CLOSED: checker approves LIFT
  DISMISSED --> [*]
  CLOSED --> [*]
```

A dismissed case is re-opened by a new run only if the list entry changed version (the unique key includes the entry version), so an operator is not asked the same question every day.

## Contract sketch

OpenAPI, `services/customer/api/openapi.yaml` (additive; the `payment-facts` schema is unchanged). All paths are under the operator guard; money is not involved.

```yaml
/api/v1/operator/screening/cases:
  get:   {operationId: listScreeningCases, parameters: [status, partyId, runId, cursor], responses: {'200': CaseList}}
/api/v1/operator/screening/cases/{caseId}:
  get:   {operationId: getScreeningCase, responses: {'200': Case, '404': Problem}}
/api/v1/operator/screening/cases/{caseId}/proposals:
  post:  # maker
    operationId: proposeCaseDisposition
    parameters: [{$ref: IdempotencyKey}]
    requestBody: {action: {enum: [RESTRICT, SUSPEND, DISMISS, LIFT], x-extensible-enum: true}, reason: string (required, max 500)}
    responses: {'201': Proposal, '409': CASE_NOT_OPEN | PROPOSAL_ALREADY_PENDING, '422': ACTION_NOT_ENABLED}
/api/v1/operator/screening/proposals/{proposalId}/approve:
  post:  # checker; 403 MAKER_CANNOT_APPROVE; 409 PROPOSAL_NOT_PENDING; 200 Proposal (applied)
/api/v1/operator/screening/proposals/{proposalId}/reject:
  post:  # checker; body {reason}; 200 Proposal
/api/v1/operator/screening/runs:
  get:   {operationId: listRescreenRuns}       # run_id, trigger, listVersions, status, screened, hits
  post:  {operationId: startRescreenRun}       # MANUAL; maker-checker not needed, it only reads; audited; 202 Run
/api/v1/operator/screening/runs/{runId}:
  get:   {operationId: getRescreenRun}
```

`Case` fields: `caseId`, `partyId`, `status`, `matchedList`, `entryId`, `score` (integer), `runId`, `listVersions` (map list to version), `openedAt`, `lastSeenRunId`, `proposal`. Reads are unmasked only for the operator role. `partyId` is the key; the case API never returns `fullName` beyond what the operator needs, and its responses are `Cache-Control: no-store`. Error codes follow RFC 9457 with `x-horus-error-codes`.

Screening adapter, additive in `libs/adapter-sdk/api/screening-adapter.yaml`:

```yaml
/screening/v1/lists:
  get: {operationId: listScreeningLists, scope: screening:read,
        responses: {'200': {lists: [{listId, version, publishedAt}]}}}
/screening/v1/customer-screens:
  post: {operationId: screenCustomers, scope: screening:write, parameters: [IdempotencyKey],
         requestBody: {runId, parties: [{partyId, fullName, identifierFingerprint?}]},   # at most 100
         responses: {'200': {listVersions: {...}, results: [{partyId, status: CLEAR|POSSIBLE_HIT|TRUE_HIT,
                     matchedList, entryId, entryVersion, score}]},
                     '503': SCREENING_UNAVAILABLE}}
```

The run never clears a customer on `503`: it pauses, keeps the cursor and retries; a run that cannot finish within `rescreen.runDeadline` raises an alarm and stays `RUNNING`. Never a silent partial pass.

AsyncAPI, `services/customer/api/asyncapi.yaml` (new file, topic `customer.events.v1`, key `tenantId:partyId`, CloudEvents envelope as in `services/iam/api/asyncapi.yaml`):

```yaml
customer.restricted.v1:
  subject: partyId
  data: {partyId, control: RESTRICTED|SUSPENDED, previous: {restricted, status}, caseId,
         proposalId, makerId, checkerId, effectiveAt, reasonCode: COMPLIANCE}
customer.restriction-lifted.v1:
  data: {partyId, control, caseId, proposalId, makerId, checkerId, effectiveAt}
```

The event carries no list name, score or entry (no tipping-off; consumers such as the alert path show only the generic wording). It is additive and registered with `FULL_TRANSITIVE` (D-055). `makerId` and `checkerId` are operator ids for the audit stream, never shown to a customer.

Data (Flyway `V8__rescreening.sql`, every table leads with `tenant_id`; DDL only sketched):

```sql
cus_rescreen_run      (tenant_id, run_id PK, trigger, list_versions jsonb, status, cursor text,
                       screened bigint, hits int, started_at, finished_at, lease_until, lease_owner)
cus_screening_case    (tenant_id, case_id PK, party_id, list_id, entry_id, entry_version, status,
                       score int, run_id, list_versions jsonb, last_seen_run_id, opened_at,
                       UNIQUE (tenant_id, party_id, list_id, entry_id, entry_version) WHERE status <> 'CLOSED')
cus_control_change    (tenant_id, change_id PK, case_id, party_id, action, reason, status,
                       maker_id, checker_id, proposed_at, decided_at, UNIQUE pending per case)
cus_control_audit     (append-only: tenant_id, audit_id, change_id, event, actor, at, before jsonb, after jsonb)
```

`cus_party` gains no column: the existing `restricted` and `status` are the only source (one fact, one owner). The audit table has no update or delete grant for the service role.

## Numbers

Assumptions, to be replaced with measurements in the M2 test: 1,000,000 parties in a tenant, page of 100, ACL p99 500 ms, 4 workers, hit rate 0.05 % (500 cases per full sweep, mostly the same entries again).

- Throughput: 100 / 0.5 s = 200 parties/s per worker, 800/s with 4, so a full sweep is about 1,250 s (21 minutes). At 10x (10,000,000) it is 3.5 hours: the answer is a delta screen (new entries only) in the adapter, not more workers, which is why `entryVersion` is in the contract.
- Database: reads are keyset pages on `(tenant_id, party_id)`, an index scan, about 10,000 page reads per sweep. Writes are hits only: 500 cases and a counter update per page (10,000 small updates over 21 minutes, under 10 per second). Connections: one per worker in a short transaction, never held across the ACL call, so 4 workers need at most 4 pooled connections beside the request path.
- Lock contention: the lease row is the only hot row, updated once per page. No lock on `cus_party` during a run. The approval step locks one party row and one case row for a few milliseconds.
- Payment path cost: none added to `payment-process` start (it already reads the facts); `payments` adds one facts read per accepted order, about 5 ms at p99 on the in-cluster path. The RECHECK adds one read (the 18 remote steps per PayNow payment in `payment-process-design.md` become 19).
- Staleness: from approval commit to the first refused payment is the length of one in-flight facts call (no cache): below one second.

## Scope: M2 and later

M2 (the exit gate): the run use case with the trigger by list version poll and a scheduled sweep, resumable, with `run_id` and list versions; case, maker-checker for `RESTRICT`, `SUSPEND`, `DISMISS`, `LIFT`; audit; `customer.restricted.v1` and the lift event; the two ACL endpoints and the mock's list-update control; `customer-operator` client, `compliance-operator` role and two seeded users; `payments` check and the `payment-process` RECHECK; contract tests for both services; the M2 demo adds one scripted run (see below). Operators work through the API only (D-101).

Later, each its own issue: provider push trigger; delta screening by entry version; date of birth and identifier matching, joint holders and related parties; PEP and adverse-media lists; case screen in the M5 back office; ageing, SLA alarm and four-eyes escalation; a core lien or freeze through `core-acl` once the sanctions-freeze duty is defined with the bank (today freezes belong to the hub and the core, `payment-process-design.md` line 157, and this design stops the channel, not the account); STR hand-off; sampling and model validation; per-tenant retention rules for cases.

**Is a demo-only list-update trigger enough for M2? No, with one small exception.** The control is "re-screen when a list is updated, and periodically". If the demo calls an endpoint that starts a run, the demo shows a run, not the control: nothing would prove the poll, the version comparison or the schedule. The cheap version that is honest: the real poll and the real schedule ship in M2 (a poll is a few dozen lines and a lease), and the demo moves the *list version in the mock* (`POST /control/list-update`) and shortens the poll interval through the profile. What may wait is the provider push, since the poll covers it with a delay. A manual `startRescreenRun` also ships, as the operator's emergency button.

M2 demo path (extends the scripted run): add a customer with a name that the mock treats as a hit; bump the list version; wait one poll; list the case; maker proposes RESTRICT; the same maker is refused approval; the checker approves; the next transfer is refused with the generic payment-not-possible wording; the audit and the event show maker, checker, run id and list versions.

## Consequences

- The D-110 sentence "under ongoing monitoring" becomes true. Until this ships, the exemption is a risk accepted without its control: `THREAT-MODEL.md` R-02 records it and closes when this is built.
- `customer` gains a module and a second consumer of the screening ACL. The ACL contract grows additively; any bank screening gateway must implement the two endpoints or run with `rescreen.enabled=false`, which the profile validator refuses for a bank profile (the floor).
- Moving `OperatorSession` to `horus-commons` touches `payments` (a package change and a test). Behaviour is unchanged and is covered by `KillSwitchApiTest`.
- Name-only matching (the party holds `full_name` and an identifier fingerprint, no date of birth) will produce false positives. Operators dismiss them. The match quality is the provider's concern; the design keeps the case and the dismissal audited so the bank can show its work.
- A restricted customer sees the generic refusal and cannot learn why (no tipping-off). Customer support must not be given the case detail; the case API is the only place it appears.

## Decisions needed

For Luong (product owner), or Mai where she holds the use case:

1. Accept B (`customer` owns it) over a new `compliance` service for M2, with the later extraction named.
2. Confirm that M2 does not exit without this design built (the gate Bảo set), and that the demo moves the mock list version rather than calling a start endpoint.
3. Confirm that the checker also approves **dismissal** of a hit, not only restriction (recommended: a dismissed true hit is the larger risk).

For Bảo (domain, defaults are profile values and can be changed without code):

4. Poll interval 15 minutes, periodic full sweep every 7 days, `POSSIBLE_HIT` opens a case (score at or above 70), case ageing alarm at 2 working days.
5. Whether a confirmed sanctions hit sets `restricted` only, with `SUSPEND` kept for fraud and conduct cases, or sets both. Recommended: `RESTRICTED` for sanctions, `SUSPENDED` for conduct, both available.
6. Who may work cases: one role `compliance-operator` for maker and checker (recommended for M2) or two roles.
7. Whether the channel restriction is enough for M2 or the bank also expects a core freeze through `core-acl` (recommended: later, with the bank's freeze process).
