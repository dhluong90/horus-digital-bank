# Payment process design: reusable subprocesses, plug-in rails and bank profiles

_Status: proposed, 28 Nov 2026. Decision record: [ADR-0007](../adr/0007-reusable-payment-subprocesses-and-bank-adaptation.md), which refines [ADR-0003](../adr/0003-configurable-payment-process.md). Directions: product owner decision, 28 Nov 2026 (reusable subprocesses, loose coupling, plug-and-play types, methods and rails), and his acceptance the same day of every MVP recommendation in the payment process review (23 MVP-must gaps, eligibility E1 to E5, account validation V1 to V9, the posting scheme). Banking content stays in [payments-singapore.md](payments-singapore.md). The services are in the [service catalogue](service-catalogue.md); the API rules are in [api-design-principles.md](api-design-principles.md)._


> **Refined by [ADR-0009](../adr/0009-one-payment-order-variation-by-configuration.md) (9 Dec 2026, D-084): one Payment Order for every payment method.** `payments` exposes `/api/v2/payment-orders` with the creditor chosen by kind; a payment type is a profile entry (`family`, `serviceLevel`, `creditorKinds`, `methods`, `schedule`, `disabledStages`, `ruleSets`) and every method is a plug-in (`PROXY_DIRECTORY`, `QR_DECODER`, `BILLER_DIRECTORY`, `FX_QUOTE_PROVIDER`). The profile schema is `profiles/schema/profile.schema.yaml`; the current bank-a profile is `profiles/bank-a/profile.yaml`, which supersedes the example in section 6.2. Screening reviews start from and return to `VALIDATED` (ADR-0009 state table).
>
> **Amended by [ADR-0008](../adr/0008-channel-stops-at-payment-hub.md) (8 Dec 2026, D-076 to D-078): the digital channel stops at the bank's payment hub.** What changes in this document:
> - Rails are no longer plug-ins of the digital bank. `pay-route-and-execute-v1` and `pay-rail-fast-v1` give way to one hub submission stage, working name `pay-hub-submit-v1` (submit to `/hub/v1`, wait for hub status, query status on timeout, never resubmit). The rule set `pay-rail-selection` becomes `pay-hub-routing` (on-us or hub, hub service level). The rail capability registry becomes a service-level capability record per tenant. The generated dispatcher is needed only when a tenant has more than one execution target. `pay-rail-onus-v1` stays until ADR-0008 Q2 is answered.
> - `pay-posting-v1` and `pay-core-sync-v1` are dropped with the Ledger (D-080): settlement and GL posting are the hub's and core's. The mandatory money-safety stages are `pay-funds-reservation-v1` (limit counter always; channel hold only in pattern B) and the hub submission stage.
> - `payment-inbound-credit` shrinks to an alert on the hub's credit advice (section 3.2); `payment-inbound-return` becomes applying the hub's return event to the order.
> - Recall becomes a recall request to the hub; `camt.056`, `camt.029`, `pacs.004` and `camt.053` are handled by the hub. Stand-in during core close-of-business is the bank's (core or hub, D-081), and Money Lock is a core lien (D-080).
> - The order lifecycle follows ADR-0008 (`INITIATED`, `VALIDATED`, `AUTHORISED`, `ROUTED`, `SENT`, then `SETTLED`, `FAILED` or `RETURNED`, with the side states of section 3.3).
> - **Decided on 9 Dec 2026 (D-080 to D-083).** `ledger` leaves the digital bank: `pay-posting-v1` and `pay-core-sync-v1` are dropped, and the earmark stage `pay-funds-reservation-v1` calls `payments`, which places an optional channel hold through `core-acl` (pattern B, a tenant setting) and keeps the reference in its register; by default the hub checks funds (pattern A). Stand-in is the bank's (D-081, superseding D-061). Calls are synchronous up to the hub's acknowledgement and events after it (D-082); the parent and the BFF listen only to `payments.events.v1`, keyed `tenantId:paymentId`; the step-up message is `payments.order.signed.v1`. Every hub submission carries `validUntil`, a receipt deadline; "not found" after it is a final `FAILED` with `NOT_RECEIVED_BY_HUB` only where the backend declares that its hub honours `validUntil`, otherwise the order goes to the four-eyes repair queue (D-083). A payment is submitted to the hub once, ever: a hub reject is final, and `pay-repair-v1` has no retry into the hub submission stage (clarification of D-082, 9 Dec 2026). The flows, event catalogue and timeouts are in the [payment flow design](payment-flow-design.md), which wins where this document conflicts.
> - Sections 5 and 8 are rewritten for the hub; the work breakdown in section 11 lists the items this makes obsolete or changes. Text elsewhere that still names rails, rail adapters, posting schemes or the sub-ledger describes the 28 Nov 2026 design and is superseded where it conflicts with ADR-0008.
## 1. What this document fixes

| Question | Answer, section |
|---|---|
| Which processes and subprocesses exist, and what does each promise? | Sections 3 and 4 |
| How does one PayNow payment run through the bank's hub, including a timeout with no answer? | Section 5 |
| What is a bank profile, and how is a second bank onboarded? | Sections 6 and 7 |
| How does a new method, service level or hub plug in? | Section 8 |
| Will it be fast enough, and what does it cost? | Section 9 |
| What changes in which service, and which contracts are new? | Section 10 |
| What does the delivery lead create as issues? | Section 11 |

## 2. Three axes and one canonical model

A payment is described on three independent axes. Any valid combination is configuration.

| Axis | Values in the MVP | Later | Where it is declared | Code needed to add one |
|---|---|---|---|---|
| **Payment type**: what the customer does | `SG_INTERNAL_OWN`, `SG_INTERNAL_THIRD_PARTY`, `SG_P2P` (FAST or PayNow), `SG_BILL`, `SG_INBOUND_CREDIT` | scheduled, batch, mandate, cross-border | Payment-type record in `payments`, maker-checker (ADR-0003) | None |
| **Method**: how the creditor is identified | `ACCOUNT_SG`, `PAYNOW_MOBILE`, `PAYNOW_NRIC`, `PAYNOW_UEN`, `SGQR`, `BILLER_REF` | `VIETQR`, `DUITNOW_ID`, `PROMPTPAY_ID`, `UPI_VPA` | Method entry in the bank profile; resolved through `ProxyDirectoryPort` | A directory adapter module in the rail adapter that owns that scheme network |
| **Rail**: which scheme moves the money | `ONUS`, `FAST` | `GIRO`, `MEPS`, `XB_PROMPTPAY`, `XB_DUITNOW`, `XB_UPI`, `NAPAS` | Rail capability record in `payments`, flag in the bank profile | A rail adapter (service or module) and one rail subprocess (section 8) |

```mermaid
flowchart LR
  T["Payment type<br/>internal, P2P, bill, inbound"]
  M["Method<br/>account, PayNow proxy, SGQR, biller ref"]
  DIR["ProxyDirectoryPort<br/>through payment-hub-acl"]
  C["Canonical PaymentInstruction<br/>pain.001 based"]
  RS["pay-hub-routing<br/>type, method, amount, currency,<br/>destination, availability, cut-off"]
  CAP[("Service-level capability record<br/>limits, hours, currencies, name check")]
  R["Hub submission stage<br/>pay-hub-submit-v1, on-us until Q2"]
  AD["payment-hub-acl /hub/v1<br/>ISO 20022 stays in the bank hub"]
  T -- "1. allowed methods" --> M
  M -- "2. resolve" --> DIR
  DIR -- "3. creditor account, bank, masked name" --> C
  C -- "4. decide" --> RS
  CAP -. "5. capabilities and availability" .-> RS
  RS -- "6. on-us or hub, service level" --> R
  R -- "7. canonical order" --> AD
  classDef client fill:#E3F2FD,stroke:#1565C0,color:#16231F
  classDef host fill:#E8F5E9,stroke:#2E7D32,color:#16231F
  classDef engine fill:#E0F2F1,stroke:#00796B,stroke-width:2px,color:#16231F
  classDef db fill:#FFF8E1,stroke:#F9A825,color:#16231F
  classDef external fill:#F3E5F5,stroke:#6A1B9A,color:#16231F
  class T,M client
  class C host
  class RS,R engine
  class CAP db
  class DIR,AD external
```

### 2.1 Canonical `PaymentInstruction`

It is defined once in `libs/adapter-sdk/api/payment-hub-acl.yaml` (ADR-0008; was `rail-adapter.yaml`) and used by `payment-hub-acl`, `payments` and the process. Money is `{ currency, amountMinor }` (AP-12). ISO 20022 element meanings are written as camel case. There is no XML outside the adapters (AP-23).

| Group | Fields | ISO source |
|---|---|---|
| Ids | `paymentId`, `endToEndId` (at most 35 characters), `uetr` (UUIDv4; the hub's where it assigns its own, recorded against `paymentId`), `instructionId` (one per payment: a payment is submitted to the hub once) | pain.001 `PmtId`, pacs.008 `PmtId` |
| Debtor | `partyId`, `accountId`, `name` | `Dbtr`, `DbtrAcct` |
| Creditor | `account { scheme: SG_ACCOUNT, IBAN or VN_ACCOUNT, id, bankId }`, `proxy { type, value }` (only until it is resolved), `name`, `nameConfirmedHash` | `Cdtr`, `CdtrAcct`, `CdtrAgt`, `Prxy` |
| Amount | `instructedAmount`, `chargeBearer` (`SLEV` for domestic) | `InstdAmt`, `ChrgBr` |
| Purpose and remittance | `purposeCode`, `remittance.unstructured` (at most 140 characters [VERIFY per scheme]), `remittance.reference` (biller reference) | `Purp`, `RmtInf` |
| Method | `method { kind: ACCOUNT, PROXY, QR or BILLER, scheme, lookupId }` | none (HORUS) |
| Dates | `requestedExecutionDate`, `valueDate` (stamped by route) | `ReqdExctnDt`, `IntrBkSttlmDt` |
| Routing and hand-off | `serviceLevel` (`INSTANT`, `GIRO`, `HIGH_VALUE`, `XB_PAYNOW`, `SWIFT`), `validUntil` (receipt deadline, D-083), `fxQuoteId`, `holdReference` (pattern B only) | `SvcLvl` (HORUS codes) |

## 3. Parent processes

### 3.1 `payment-order` (single outbound credit transfer)

Every box with a double border is a call activity. A gateway follows each call and routes on `result.outcome`. Every gateway has a default flow to `pay-repair-v1`, which is not drawn. Every call activity also has a timer boundary that routes to `pay-repair-v1` (section 3.4). `RETRY_STAGE` is the only way back into a stage, and only into `pay-funds-reservation-v1`: the hub submission stage is never re-entered (section 4, Idempotency; clarification of D-082). Redrawn on 9 Dec 2026 for ADR-0008, D-080 and D-081: no posting, no core sync, no channel stand-in. `create-order`, `reject-order` and `complete-order` are the parent's own remote service tasks on `payments`.

```mermaid
flowchart TB
  S(["Payment requested<br/>TX1: case, uetr, profile version"])
  CO["create-order<br/>payments"]
  EL[["pay-eligibility-v1"]]
  AV[["pay-account-validation-v1<br/>occurrence 1"]]
  AS[["pay-anti-scam-v1"]]
  LC[["pay-limit-check-v1"]]
  SC[["pay-screening-v1"]]
  AU[["pay-authentication-v1"]]
  RV[["pay-account-validation-v1<br/>occurrence 2, only after a wait"]]
  FR[["pay-funds-reservation-v1<br/>counter; hold in pattern B only"]]
  RE[["pay-hub-submit-v1<br/>submitted once, ever"]]
  UO[["pay-unknown-outcome-v1"]]
  HW[["hub wait<br/>wait step of pay-hub-submit-v1,<br/>no resubmission"]]
  RP[["pay-repair-v1<br/>release, resolve with hub evidence,<br/>raise to the bank"]]
  RT{"retry funds reservation<br/>only"}
  CP[["pay-compensation-v1"]]
  NT[["pay-notify-v1"]]
  OK(["complete-order<br/>SETTLED"])
  NO(["reject-order<br/>REJECTED, EXPIRED, BLOCKED or FAILED"])
  S --> CO --> EL
  EL -- "ELIGIBLE or SKIPPED" --> AV
  AV -- "VALID or SKIPPED" --> AS
  AS -- "ALLOWED or SKIPPED" --> LC
  LC -- "WITHIN_LIMIT or SKIPPED" --> SC
  SC -- "CLEAR or SKIPPED" --> AU
  AU -- "NOT_REQUIRED or SKIPPED" --> FR
  AU -- "AUTHORISED" --> RV
  RV -- "VALID or SKIPPED" --> FR
  FR -- "HELD or SKIPPED (pattern A)" --> RE
  RE -- "SETTLED" --> NT
  RE -- "UNKNOWN" --> UO
  UO -- "SETTLED" --> NT
  UO -- "UNRESOLVED" --> RP
  UO -- "ROUTED (ACCP or PDNG)" --> HW
  RE -- "stand-in deadline passed, still PDNG" --> RP
  HW -- "SETTLED" --> NT
  HW -- "REJECTED, final" --> CP
  HW -- "stand-in deadline passed, still PDNG" --> RP
  HW -- "no status" --> UO
  RP -- "COMPLETED, hub evidence of settlement" --> NT
  RP -- "RETRY_STAGE" --> RT
  RT --> FR
  REF{"refused, blocked<br/>or expired"}
  EL & AV & AS & LC & SC & AU & RV & FR --> REF
  REF --> CP
  RE -- "REJECTED, final" --> CP
  UO -- "ABSENT" --> CP
  RP -- "RELEASED, hub evidence of reject or absence" --> CP
  CP --> NO
  NT --> OK
  classDef client fill:#E3F2FD,stroke:#1565C0,color:#16231F
  classDef host fill:#E8F5E9,stroke:#2E7D32,color:#16231F
  classDef engine fill:#E0F2F1,stroke:#00796B,stroke-width:2px,color:#16231F
  classDef db fill:#FFF8E1,stroke:#F9A825,color:#16231F
  classDef external fill:#F3E5F5,stroke:#6A1B9A,color:#16231F
  classDef obs fill:#ECEFF1,stroke:#546E7A,color:#16231F
  class S,OK,NO client
  class CO host
  class EL,AV,AS,LC,SC,AU,RV,REF engine
  class FR db
  class RE external
  class UO,RP,CP,HW obs
  class NT host
```

Notes:
- `reject-order` also calls `pay-notify-v1`, so the customer gets the refusal. The notification is drawn only once.
- A `SCREENING` outcome of `BLOCKED` (the optional channel name pre-check) sends the case through `pay-compensation-v1`. Sanctions freezes and suspicious transaction reports belong to the hub and the core (MAS sanctions regulations, Notice 626); the channel places no freeze and shows a hub screening hold as "processing".
- `pay-repair-v1` `ESCALATED` (raise a case to the bank) leaves the item open and the order unchanged; it is not drawn as an exit.
- The hub wait after `pay-unknown-outcome-v1` returns `ROUTED` re-enters the wait of `pay-hub-submit-v1` (status timer, or `hubPendingDeadline` while `hubPending`) without a resubmission. A submit that timed out during the core's end of day and then gets `PDNG` therefore waits for the stand-in deadline and does not become a repair item. If that deadline passes and the hub still answers `PDNG`, the order stays `ROUTED` with `hubPending`, never `UNKNOWN`, and the process opens a repair case of kind `STUCK_AT_HUB` with the action `ESCALATED` (raise to the bank). Operations chase the hub team; they do not run status matching.
- If the debit account is gone at re-validation (`occurrence = 2`), the result is `REJECTED`, and the only thing to release is the limit counter.
- The engine compensation stack is not used in the parent (engine gap EG-4). `pay-compensation-v1` reads the `reservations` variable and runs in reverse order.

### 3.2 `payment-inbound-credit` (reduced by ADR-0008)

The bank's hub answers the scheme, credits the account through the core, and returns credits it cannot apply. The digital bank no longer validates, screens, posts or returns inbound credits. It consumes `payment-hub.credit.received.v1` (or the core's credit advice) in `payments` and sends the real-time credit alert through `pay-notify-v1`; no engine instance is needed when the alert is the only step. A Home projection update follows from the same event. The 28 Nov 2026 design (accept or reject within the scheme timeout, `INBOUND_CREDIT` and `UNAPPLIED` posting schemes, pacs.004 return of unapplied credits) moves to the later Payment Hub accelerator.

```mermaid
flowchart LR
  HUB(["Bank payment hub<br/>credit applied by the core"])
  HA["payment-hub-acl<br/>payment-hub.credit.received.v1"]
  PAY["payments<br/>inbound advice record, idempotent on hub reference"]
  NT[["pay-notify-v1<br/>event INBOUND_CREDITED"]]
  CB["customer-bff<br/>Home projection"]
  HUB -- "1. credit advice" --> HA
  HA -. "2. event" .-> PAY
  PAY -- "3. alert" --> NT
  PAY -. "4. projection event" .-> CB
  classDef host fill:#E8F5E9,stroke:#2E7D32,color:#16231F
  classDef external fill:#F3E5F5,stroke:#6A1B9A,color:#16231F
  classDef client fill:#E3F2FD,stroke:#1565C0,color:#16231F
  class PAY,NT host
  class HUB,HA external
  class CB client
```

### 3.3 Case and order status

`payments` owns the order state and serves it (`GET /api/v1/payment-orders/{id}`, 13 states). ADR-0008 adds `VALIDATED` and `ROUTED`, and renames `RESERVED` to `AUTHORISED` and `COMPLETED` to `SETTLED`; the table below keeps the current names until that rename ships, and `SENT`, `FAILED`, `UNKNOWN` and `COMPLETED` are now driven by hub events. The target lifecycle, including `ROUTED`, `PDNG` as `ROUTED` with `hubPending`, and the rule for a final "not found", is the [payment flow design](payment-flow-design.md) section 4.4, which wins where this table differs. Updated 9 Dec 2026: no channel stand-in (D-081), no posting or core sync (D-080), no channel freeze. The process drives every transition through a step call (overview section 3.3) and keeps no copy. The case in `payment-process` holds only its own facts: `stage` (the active call activity), `attempts`, `reservations`, the profile version and the `uetr`.

`GET /process/v1/payments/{id}` returns `{ stage, orderStatus, ... }`. `orderStatus` is read through from `payments` on each request with a 300 ms timeout. If `payments` is slow or down, the field is `null` and `stage` still returns, so the process endpoint never serves a stale order state. The BFFs read lists and the SSE feed from `payments` directly. This table replaces the three POC states (review finding D2).

| From | Trigger (subprocess, outcome) | To | Event `payments.order.*.v1` |
|---|---|---|---|
| none | `create-order` | `INITIATED` | `initiated` |
| `INITIATED` | eligibility, validation, anti-scam, limit: refused | `REJECTED` | `rejected` |
| `INITIATED` | screening: possible hit, review opened | `PENDING_REVIEW` | `screening-hold` |
| `PENDING_REVIEW` | review: cleared | `INITIATED` | `screened` |
| `PENDING_REVIEW` | review: true hit on the channel pre-check (any freeze and STR are the hub's and core's) | `BLOCKED` | `blocked` |
| `INITIATED` | authentication: step-up required | `PENDING_AUTH` | `authorisation-requested` |
| `PENDING_AUTH` | authentication: 300 s timer | `EXPIRED` | `expired` |
| `INITIATED` | scheduled payment created for a future run date | `SCHEDULED` | `scheduled` |
| `SCHEDULED` | execution-date timer fires; re-run eligibility, validation, controls and limits | `INITIATED` | `initiated` |
| `INITIATED`, `PENDING_AUTH` | funds-reservation: `HELD` (pattern B) or `SKIPPED` (pattern A); counter reserved | `RESERVED` (`AUTHORISED`) | `authorised` |
| `INITIATED`, `PENDING_AUTH` | funds-reservation: refused | `REJECTED` | `rejected` |
| `RESERVED` | hub accepted (`ACCP`) or pending (`PDNG`), or in settlement (`ACSP`) | `SENT` (`ROUTED`, then `SENT`, in ADR-0008) | `routed`, `sent` |
| `SENT` | hub rejected (final; no resubmission); compensation done | `FAILED` | `failed` |
| `RESERVED`, `SENT` | hub status timer, no answer after the queries | `UNKNOWN` | `status-unknown` |
| `UNKNOWN` | unknown-outcome: `ABSENT` (rejected, or final "not found" where the hub honours `validUntil`); compensation done | `FAILED` | `failed` |
| `SENT`, `UNKNOWN` | hub settled (`ACSC`), or repair `COMPLETED` with hub evidence | `COMPLETED` | `completed` (`settled`) |
| `COMPLETED` (`SETTLED` in ADR-0008) | hub return event or accepted recall applied | `RETURNED` | `returned` |

```mermaid
stateDiagram-v2
  [*] --> INITIATED
  INITIATED --> SCHEDULED: future value date
  SCHEDULED --> INITIATED: run date timer fires
  INITIATED --> REJECTED: refused by a check
  INITIATED --> PENDING_REVIEW: possible hit
  PENDING_REVIEW --> INITIATED: cleared
  PENDING_REVIEW --> BLOCKED: true hit
  INITIATED --> PENDING_AUTH: step-up required
  PENDING_AUTH --> EXPIRED: 300 s
  INITIATED --> RESERVED: counter reserved, hold in pattern B
  PENDING_AUTH --> RESERVED: signed, counter reserved
  INITIATED --> REJECTED: hold refused
  PENDING_AUTH --> REJECTED: hold refused
  RESERVED --> SENT: hub accepted or pending
  RESERVED --> UNKNOWN: submit timed out
  SENT --> FAILED: hub rejected, final
  SENT --> UNKNOWN: no answer
  UNKNOWN --> FAILED: rejected, or final not found
  SENT --> COMPLETED: hub settled
  UNKNOWN --> COMPLETED: found settled
  COMPLETED --> RETURNED: returned
  REJECTED --> [*]
  EXPIRED --> [*]
  BLOCKED --> [*]
  FAILED --> [*]
  RETURNED --> [*]
  COMPLETED --> [*]
```

`SCHEDULED` is promoted into Slice 6 (`D-072`, superseding `D-066`) so future-dated transfers and "Split it" on the over-limit screen ship together for the Singapore production release. Note: `D-008` and `D-013` remain recorded in `docs/decisions.md`.

### 3.4 Waiting, timeouts and stuck children

**Stage timeout.** Every call activity has an interrupting timer boundary, `stageTimeouts.<subprocess>` in the profile, default 60 s. It routes to `pay-repair-v1` with `case.stuckStage` set and opens a work item. Five calls are exempt because they carry their own deadline: authentication (300 s), screening (review SLA inside the child), unknown-outcome (resolution deadline), repair (SLA escalation) and the rail (`capability.timeout`). A technical failure in a child stays an incident there (ADR-0007 D2.3). The parent no longer waits on it for ever: the boundary fires, the token leaves the call, and any late result from the child is dropped. Every step is keyed, so a child that finishes late repeats nothing.

**Money held by a stuck child.** If a child crashes between the `core-acl` hold call (made by `payments`) and its result, the parent never learns the id. Compensation and repair therefore do not depend on ids alone. `release-hold` and `release-counter` accept the originating key `{paymentId}:{subprocess}:{step}:{occurrence}`, and `pay-compensation-v1` derives the key of every stage that may have started (a no-op if nothing was placed). Two sweeps are the last defence: the hold expiry sweep of the register in `payments` (D-080; was the ledger's W32) and a counter reservation expiry sweep in `payments` (W94). The counter reservation carries `expires_at` = now + `limitReservationTtl` (profile, default the hold expiry plus the resolution deadline). The sweep releases a reservation only when its order is terminal and not `COMPLETED`, or never left `INITIATED`. `payments` owns both the counter and the order state, so the sweep reads no other service's data.

**Waiting for a message.** Engine 1.0.0 does not buffer a message. One that arrives while no catch waits for it is refused with `MESSAGE_NOT_CORRELATED` and forgotten (spike W79, [result](spikes/w79-message-arming.md)). The pattern below is therefore required, not optional.

```mermaid
flowchart TB
  F{{"Parallel fork, one transaction"}}
  A["Branch A: remote step<br/>execute, or pending-auth"]
  B{"Branch B: event-based gateway<br/>armed in the same transaction"}
  M1["catch accepted.v1"]
  M2["catch rejected.v1"]
  T["timer from the profile"]
  R["authoritative read<br/>status enquiry, order, journal"]
  O(["outcome"])
  F --> A
  F --> B
  B --> M1 --> O
  B --> M2 --> O
  B --> T --> R --> O
  classDef engine fill:#E0F2F1,stroke:#00796B,stroke-width:2px,color:#16231F
  classDef host fill:#E8F5E9,stroke:#2E7D32,color:#16231F
  classDef obs fill:#ECEFF1,stroke:#546E7A,color:#16231F
  class F,B,M1,M2,T engine
  class A,R host
  class O obs
```

1. **Arm first.** The wait sits on a branch forked together with the send. The catch is armed in the same transaction that creates the send job, and the job runs only after commit. So the answer, even an immediate one from the mock FAST, finds the catch armed. Never put the catch after the send step in sequence: the answer would be refused (spike W79).
2. **Authoritative read on timer.** A timer never means failure. It ends in a read: the hub status query, the order record (authentication: was it signed?). A lost message costs latency only, and the 20 s timer cannot fire on a payment that succeeded without the read finding it.
3. **Hub status reads first after a gap.** A hub event may arrive before a child arms its catch, so `pay-unknown-outcome-v1` starts with a status query, then waits on the message or its retry timer. (Was "core sync reads first"; `pay-core-sync-v1` is dropped with the Ledger, D-080.)
4. **Consumer retry.** The engine refuses a message that finds no waiting catch and keeps nothing (spike W79), so this retry is required. The consumer of `payments.order.*` retries a correlation that finds no waiting instance 3 times over 5 s before it logs and drops the message.

Spike W79 result (engine 1.0.0, [details](spikes/w79-message-arming.md)): an answer sent inside the send step is delivered when the catch sits on a forked branch (armed in the start transaction), and is refused when the catch follows the send step in sequence. An answer before the instance exists, or after its timer fired, is refused. A send step and its catch are therefore never put in sequence. The poll loop on the authoritative read (timer 1 s, read, loop) also works with no message at all, so it stays as a second line, not as the plan.

## 4. Subprocess contracts

**Envelope.** Every call passes `paymentId`, `uetr`, `paymentType`, `channel`, `tenantProfileVersion`, `occurrence` (default 1), and `stageEnabled` (boolean, default `true`, resolved from `stages.<subprocess>.enabled` and `paymentTypes.<type>.disabledStages`). Tenancy comes from the engine (the child runs in the parent's tenant) and never from a variable. A step handler calls a service with the client-credentials token of `payment-process` and the header `X-Tenant-Id` set from the instance's tenant. The callee checks that the service identity may act for that tenant and rejects a mismatch (W84a, W84b).

**Result.** Every subprocess returns exactly one output, `result = { outcome, reasonCode, decisions[], facts }`. `decisions` holds `{ ruleSet, version, ruleId }` for every rule evaluated. The parent maps it with `<horus:output name="<stage>" from="result"/>`. Toggleable stage subprocesses begin with an entry gateway on `stageEnabled`: when `false`, the subprocess returns `{ outcome: "SKIPPED", reasonCode: "STAGE_DISABLED", decisions: [], facts: {} }` with zero external HTTP calls (ADR-0007 D2 rule 9).

**Errors.**
- No subprocess lets a BPMN error escape (engine gap EG-1). A business refusal is an `outcome` value plus a `reasonCode` from the catalogue (AP-10).
- A technical failure stays an incident in the child. The parent leaves it through the stage timeout (section 3.4).
- A child that ends `FAILED` reaches the parent as `CHILD_FAILED`, and an error boundary routes it to `pay-repair-v1`.
- The refusal codes are reserved as BPMN error codes for the day the engine propagates them.

**Idempotency and `occurrence`.** The key of every remote step is `{paymentId}:{subprocess}:{step}:{occurrence}`. It is deterministic, so a retried child (a new instance, with new job ids) repeats nothing: the same key replays the original result.

- **Who owns the counter.** `occurrence` is an attempt counter per subprocess key, held in the case as `attempts[<subprocess>]`, starting at 1. The parent puts `attempts[<subprocess>]` in the envelope of each call.
- **Replay and new attempt are different.** A crash, a redelivered job or a re-run child keeps `occurrence`, so the key replays. A new attempt has a new `occurrence`, so it has a new key and runs for real.
- **Two places advance it.** The parent, on a deliberate second call of the same subprocess (re-validation is 2). And `pay-repair-v1` action `RETRY_STAGE`: the repair step bumps `attempts[<stage>]` in the case atomically, then returns `RETRY_STAGE` with `facts.retryStage`. The parent routes through the retry gateway to that stage's call activity with the new `occurrence`.
- **Retryable stages.** Only `pay-funds-reservation-v1` (for example after `CORE_UNAVAILABLE` on the channel hold). The hub submission stage is never retried and never re-entered by repair: a payment is submitted to the hub once, ever, and a hub reject is final for that order; the customer makes a new order with fresh consent and step-up (clarification of D-082, 9 Dec 2026). `pay-posting-v1` and `pay-core-sync-v1` are dropped (D-080). An operations re-release, common for SWIFT and high-value payments, would need a new end-to-end id, an attempt-scoped idempotency key, maker-checker and an amount threshold, and is a separate decision for later.
- **Hub identifiers.** `endToEndId`, `uetr` and `instructionId` are fixed per payment; the hub `Idempotency-Key` is `paymentId`. The hold's own `occurrence` advances only after the hold was released or expired. (The 28 Nov 2026 rail retry identifiers, `{uetr}-{railAttempt}`, are withdrawn with the rails.)
- **Test.** W61c (rewritten): a hub reject, then a repair item, must offer no retry of the hub submission; a replay of the submit key returns the same rejection; a funds-reservation retry after `CORE_UNAVAILABLE` places the hold with a new `occurrence`.

| Subprocess | Inputs (beyond the envelope) | `result.outcome` values and refusal codes | Remote steps (service, key step) | `facts` returned | Variation lives in |
|---|---|---|---|---|---|
| `pay-eligibility-v1` | `partyId`, `method.kind` | `ELIGIBLE`, `SKIPPED`; `REFUSED` with `CUSTOMER_NOT_ELIGIBLE`, `KYC_REVIEW_REQUIRED`, `ACCOUNT_RESTRICTED` (generic, no tipping-off), `PAYMENT_TYPE_NOT_ENTITLED`, `CHANNEL_NOT_ENTITLED`, `SEGMENT_NOT_ELIGIBLE` | `customer` party facts (`party-facts`) | `segment`, `kycState` | Rule set `pay-eligibility` (E1b grace per type, E3, E4); E1a, E1c and E2a are hard checks |
| `pay-account-validation-v1` | `debtorAccountId`, `creditor` (canonical), `method`, `direction` (`OUTBOUND` or `INBOUND`), `scope` (`FULL` or `RECHECK`) | `VALID`, `SKIPPED` (recheck only when disabled); `REJECTED` with `ACCOUNT_NOT_FOUND`, `ACCOUNT_NOT_OWNED`, `MANDATE_INSUFFICIENT`, `ACCOUNT_NOT_ACTIVE`, `ACCOUNT_RESTRICTED`, `ACCOUNT_DORMANT`, `ACCOUNT_NOT_ELIGIBLE`, `CURRENCY_MISMATCH`, `SAME_ACCOUNT`, `CREDITOR_ACCOUNT_INVALID`, `CREDITOR_CANNOT_RECEIVE`, `PROXY_NOT_FOUND`, `PROXY_LOOKUP_UNAVAILABLE`, `BANK_CODE_INVALID`, `ACCOUNT_FORMAT_INVALID`, `BILLER_NOT_FOUND`, `BILL_REF_INVALID`, `BILL_AMOUNT_INVALID`, `PAYEE_NOT_CONFIRMED` | `payments` debit account facts, read from `core-acl` `GET /core/v1/accounts/{id}` (`debit-facts`; was `ledger`, D-080); `customer` relationship (`mandate`); by method: on-us creditor facts from `core-acl` (`credit-facts`), `payments` proxy lookup confirm by `lookupId` (`proxy`), `payments` FAST participant check (`bank-code`), `payments` biller check (`biller`) | `creditorResolved` (canonical account, bank, `onUs`), `payeeNameMasked`, `debitAccountCurrency` | Rule sets `pay-account-validation` (formats, product codes per type E5a and E5b, mandate types) and `pay-payee-confirmation` (V9 per method); V1, V3, V4, V4b and V5 are hard checks. `RECHECK` re-runs V3 and V5 only |
| `pay-anti-scam-v1` | `partyId`, `deviceId`, `payeeId`, `amount`, `duplicateConfirmed` | `ALLOWED`, `SKIPPED`; `HOLD_FOR_CALLBACK` (four-eyes scam call-back review); `DUPLICATE_CONFIRM_REQUIRED`; `BLOCKED` with `DIGITAL_PAYMENTS_FROZEN` (kill switch), `PAYMENT_BLOCKED` (operator block), `COOLING_OFF_ACTIVE`, `NEW_PAYEE_CAP_EXCEEDED`, `SCAM_SIGNAL_BLOCKED` | `payments` controls (`controls`) and duplicate fingerprint check (`duplicate-check`); `iam` device facts (`device`); `customer` payee facts (`payee`); `payment-process` `FraudPort` mule check (`fraud`) | `stepUpHint` (for example `NEW_PAYEE` or `SCAM_SCORE`), `alertRequired` | Rule sets `pay-cooling-off` (window and new-payee cap per type), `pay-duplicate-check` and `pay-scam-signals` (velocity, rapid balance drain, `FraudPort` mule list); the kill switch is a hard check |
| `pay-limit-check-v1` | `partyId`, `amount`, `businessDate` | `WITHIN_LIMIT`, `SKIPPED`; `REFUSED` with `LIMIT_PER_TRANSACTION_EXCEEDED`, `LIMIT_DAILY_EXCEEDED` | `payments` atomic counter reserve (`counter`): `UPDATE ... SET used = used + :amount WHERE used + :amount <= :cap RETURNING` | `limitReservationId`, `remainingToday` | Rule set `pay-limits`: bank cap per type and channel, customer-set limit taken from facts, per-transaction cap. The counter is `(tenant, party, type, business date in the tenant's time zone)` |
| `pay-screening-v1` | `direction`, `counterpartyName`, `remittance`, `amount` | `CLEAR`, `SKIPPED`; `BLOCKED` with `SANCTIONS_HIT` (shown to the customer as the generic `PAYMENT_BLOCKED`); `REJECTED` with `SCREENING_UNAVAILABLE` (fail closed on the instant path) | `payment-process` `ScreeningPort` (`screen`), an optional channel name pre-check. A possible hit opens a compliance review task with four eyes (`horus:fourEyes="true"`) inside the subprocess. Sanctions screening of record, freezes and STRs belong to the hub and the core (MAS sanctions regulations, Notice 626); the channel places no freeze and shows a hub screening hold as pending | `screeningRef` | Rule set `pay-screening` (which checks per type, own-account skip, fail-closed flag); provider chosen per tenant by `ScreeningPort` adapter |
| `pay-authentication-v1` | `amount`, `payeeHash`, `stepUpHint` | `NOT_REQUIRED`, `SKIPPED`, `AUTHORISED`; `EXPIRED` with `STEP_UP_EXPIRED`; `FAILED` with `STEP_UP_FAILED` | `payments` mark `PENDING_AUTH` (`pending-auth`); waits for `payments.order.signed.v1` (was the message `payment.authorised`, D-082) correlated on `paymentId`, with a timer boundary from the profile (300 s). Token binding is checked locally against the `iam` JWKS | `authMethod`, `stepUpChallengeId` (audit evidence, G26) | Rule set `pay-step-up` (triggers per type: new payee, amount threshold, scam hint) |
| `pay-funds-reservation-v1` | `debtorAccountId`, `amount`, `fee` | `HELD` (pattern B), `SKIPPED` (pattern A, the default: the hub checks funds); `REFUSED` with `INSUFFICIENT_FUNDS`, `ACCOUNT_RESTRICTED`, `MONEY_LOCKED`, `CORE_UNAVAILABLE` | `payments` place hold (`hold`), which calls `POST /core/v1/holds` with the same key outside any transaction and records the core reference in its register (D-080) | `holdId`, `holdExpiresAt` | Pattern A or B and hold expiry are tenant settings in `payments` (`holds.pattern`, `holds.expiry`); no stand-in in the channel (D-081); the fee comes from rule set `pay-fee-fx` |
| `pay-route-and-execute-v1` (dispatcher). **Replaced by `pay-hub-submit-v1` (ADR-0008):** submit to `/hub/v1` through `payments`, wait for the hub status event with a timer at `hubStatusTimeout` (paused while the order is `ROUTED` with `hubPending`, when the stand-in deadline `hubPendingDeadline` applies instead), query status on timeout, never resubmit, never re-entered by repair; outcomes `SETTLED`, `REJECTED` (hub reason mapped), `UNKNOWN`, `STUCK_AT_HUB` (stand-in deadline passed, the hub still says `PDNG`: order stays `ROUTED`, repair case `ESCALATED`); rule set `pay-hub-routing` | `instruction` (canonical), `creditorResolved` | `ACCEPTED`, `REJECTED` (rail reason mapped), `UNKNOWN` | none of its own. It evaluates `pay-rail-selection` (hit policy `collect`, rows ranked), then calls the rail subprocess for `rails[0]`. It tries `rails[1]` only if the first rail answered `NOT_AVAILABLE` before sending | `rail`, `railReference`, `valueDate`, `railDecision` | Rule sets `pay-rail-selection` and `pay-cutoff-value-date`; generated per tenant from the enabled rails (EG-6) |
| **Rail plug-in contract** (withdrawn by ADR-0008, except `pay-rail-onus-v1` until Q2): `pay-rail-<code>-v1` | `instruction`, `capability` (timeout, status enquiry supported) | `ACCEPTED`, `REJECTED` with the canonical reason (for example `CREDITOR_ACCOUNT_INVALID` from AC01), `UNKNOWN` (timer fired), `NOT_AVAILABLE` (nothing sent) | `payments` execute (`execute`), which calls the rail adapter's `POST /rail/v1/credit-transfers`; a message catch on `payments.order.accepted.v1` or `rejected.v1`, correlated on `uetr`, with a timer boundary at `capability.timeout`. On-us: `ledger` creditor re-check only, because the booking is the posting | `railReference`, `schemeStatus` | The rail's own subprocess; its adapter's ISO 20022 mapping; its capability record. The contract is fixed, so any rail is swappable |
| `pay-posting-v1` (**dropped, D-080**; kept for the Payment Hub accelerator) | `holdId` (none for inbound), `postingScheme` (`ONUS_TRANSFER`, `ONUS_BILL`, `FAST_OUT`, `INBOUND_CREDIT`, `UNAPPLIED`, `RETURN_CLEARING`), `creditorResolved` | `POSTED`, `SYNC_PENDING` (the core timed out, so the Ledger queries and retries), `STAND_IN_PENDING` (booked in sub-ledger during COB, queued for catch-up sync), `SUSPENSE` (the core refused after the rail accepted: Dr A-1910, Cr L-2320) | `ledger` capture or post with the scheme (`post`) | `journalId`, `coreJournalId` | The posting scheme maps to GL codes in the `ledger` GL mapping per tenant (review section 7) |
| `pay-core-sync-v1` (**dropped, D-080**) | `journalId` | `CONFIRMED`, `SKIPPED`; `FAILED` | Waits for `ledger.core-sync.confirmed.v1` or `failed.v1` on `journalId`, with a timer boundary from the profile (including catch-up sync after COB ends) | `coreJournalId` | Timer duration in the profile; retry and stand-in catch-up policy in `ledger` |
| `pay-notify-v1` | `partyId`, `event` (`COMPLETED`, `REJECTED`, `FAILED`, `EXPIRED`, `INBOUND_CREDITED`, `RETURNED`) | `SENT`, `SKIPPED` (below threshold or stage disabled) | `customer` alerts `POST /api/v1/alerts` (`alert`) | `alertId` | Rule set `pay-notification` (threshold, channels per type); delivery adapter in `customer` (`NotificationPort`). The message is a general text without amount or payee (D-162). The payment-status Web Push from `payments-bff` stays as it is |
| `pay-compensation-v1` | `reservations { limitReservationId, holdId }` (any id may be absent after a child crash), `reason` | `COMPENSATED`; `PARTIAL` (a release failed, so a repair item is opened) | Reverse order: `payments` release hold through `core-acl` (`release-hold`, pattern B only), then `payments` release counter (`release-counter`); by id, or by derived key when the id is absent; each is a no-op if nothing was placed | `released[]` | No variation; the reverse order is fixed |
| `pay-unknown-outcome-v1` | `serviceLevel`, `uetr`, `holdId`, `validUntil` | `SETTLED`, `ROUTED` (accepted or `PDNG`: back to the hub wait, drawn as `HW` in 3.1; never repair), `ABSENT` (rejected, or `NOT_FOUND` with `final: true`, given only where the hub honours `validUntil`, after the clock-skew grace, D-083), `UNRESOLVED` (including any non-final "not found") | `payments` status query (`status:<n>`), which calls `GET /hub/v1/payment-orders/{endToEndId}`, never a resubmit; an event-based gateway waits for a late order event or the retry timer. The channel hold (pattern B) expires after the resolution deadline and after twice `hubPendingDeadline`, whichever is later, by design | `resolution`, `enquiries` | Rule set `pay-unknown-resolution` (retries, back-off, deadline per rail) |
| `pay-repair-v1` | `case` (status, history link), `allowedActions` | `COMPLETED` (hub evidence of settlement), `RELEASED` (hub evidence of reject or absence; compensation follows), `ESCALATED` (case raised to the bank), `RETRY_STAGE` (only `pay-funds-reservation-v1`) | Maker task (operations) chooses: release, mark resolved with hub evidence, raise a case to the bank, or retry the funds reservation. No resubmission to the hub, no `pacs.004`, no suspense (ADR-0008, D-080, clarification of D-082). Checker task with four eyes. Then one remote step for the chosen action (`action:<name>`); a funds-reservation retry also bumps `attempts` (see Idempotency). A non-interrupting timer escalates after the SLA (T+1) | `action`, `makerId`, `checkerId`, `evidenceRef` | Rule set `pay-repair-actions` (actions allowed per case state and amount, second checker above a threshold) |

**The `reservations` variable.** The parent does not copy ids into a record. Each stage output (`limit`, `reserve`, `screen`) is already persisted by its output mapping. An object expression in a call input does not build a map in engine 1.0.0: it arrives as text. A flat path per id works, but a path to an id that was never set fails the step with `INPUT_VARIABLE_MISSING`, which would fail the compensation call exactly when it is needed (spike W80, [result](spikes/w80-reservations-input.md)). So the parent has a local step `build-reservations` (no network, no write to the case) that takes the whole stage results as inputs and returns the map of the ids that exist, and the call passes `${instance.reservations}`. The launcher starts each stage result (`limit`, `reserve`, `screen`) as an empty map, so a stage that never ran is not a gap. Because a crash can leave an id unreturned, release by key (section 3.4) stays the safety net.

Every subprocess has a contract test in `process/payment-process` (section 10.2). The test starts it alone with input fixtures and asserts `result` for each outcome. The same tests gate any bank-specific version (ADR-0007 D4 item 3).

## 5. One PayNow payment through the bank's hub, with the UNKNOWN path

Remote calls run outside any database transaction (T-07). Each shaded box is one transaction. Arrows from `payment-process` stand for the parent or one of its children; the child name is in the label. The earmark is drawn as a channel hold placed by `payments` through `core-acl` (pattern B, an optional tenant setting, D-080); with the default pattern A the hub checks funds itself and the hold and release steps disappear. More flows (reject and compensation, UNKNOWN) are in the [payment flow design](payment-flow-design.md) section 4.

```mermaid
sequenceDiagram
  autonumber
  participant PB as payments-bff
  participant PP as payment-process
  participant PAY as payments
  participant HA as payment-hub-acl
  participant HUB as Bank payment hub (simulated backend)
  participant CA as core-acl (simulated backend)
  PB->>PP: POST /process/v1/payments, SG_P2P, PAYNOW_MOBILE, lookupId, key k1
  rect rgb(232,245,233)
    Note over PP: TX1: case, uetr, profile version, start payment-order, start pay-eligibility-v1 in the same TX
  end
  PP-->>PB: 202, Location
  PP->>PAY: create-order, key pay_1:payment-order:create:1
  Note over PP: pay-eligibility-v1, then pay-account-validation-v1 (confirms lookupId through the hub proxy lookup, masked name), pay-anti-scam-v1
  PP->>PAY: pay-limit-check-v1: reserve counter, key pay_1:pay-limit-check-v1:counter:1
  rect rgb(255,248,225)
    Note over PAY: PAY TX: atomic counter update, outbox
  end
  PAY-->>PP: limitReservationId
  Note over PP: pay-screening-v1 CLEAR, pay-authentication-v1 AUTHORISED after step-up, recheck VALID
  opt pattern B, channel hold
    PP->>PAY: pay-funds-reservation-v1: hold with expiry, key pay_1:pay-funds-reservation-v1:hold:1
    PAY->>CA: POST /core/v1/holds, same key, outside any TX
    CA-->>PAY: hold reference
    PAY-->>PP: holdId, register row HELD
  end
  rect rgb(232,245,233)
    Note over PP: TX: pay-hub-submit-v1 evaluates pay-hub-routing (service level INSTANT), arms the hub status timer
  end
  PP->>PAY: submit, key pay_1:pay-hub-submit-v1:submit:1
  PAY->>HA: POST /hub/v1/payment-orders, Idempotency-Key pay_1, uetr, validUntil
  HA->>HUB: hub-native order
  HUB-->>HA: accepted (ACCP)
  HA-->>PAY: 202, hubReference
  PAY-->>PP: ROUTED
  alt hub settles within the timer
    HUB--)HA: ACSC, debit taken by the hub and core
    HA--)PAY: payment-hub.payment.settled.v1
    PAY--)PP: payments.order.settled.v1, correlated on uetr
    PP->>PAY: complete-order SETTLED, then pay-notify-v1
  else timer fires, no answer
    rect rgb(255,235,238)
      Note over PP: TX: pay-hub-submit-v1 returns UNKNOWN, order UNKNOWN, start pay-unknown-outcome-v1
    end
    PP->>PAY: status query, key pay_1:pay-unknown-outcome-v1:status:1
    PAY->>HA: GET /hub/v1/payment-orders/{endToEndId}, never a second submission
    alt hub says settled
      HA-->>PAY: SETTLED
      PAY--)PP: settled.v1, outcome SETTLED
    else hub says rejected, or not found after validUntil where the hub honours it
      HA-->>PAY: REJECTED, or NOT_FOUND with final true (never final without the capability)
      PAY--)PP: failed, outcome ABSENT
      rect rgb(255,235,238)
        Note over PP: pay-compensation-v1: release hold, then release counter, each with its own key
      end
      PP->>PAY: release hold (pattern B), key pay_1:pay-compensation-v1:release-hold:1
      PAY->>CA: POST /core/v1/holds/{holdId}:release, same key
      PP->>PAY: release counter, then reject-order FAILED
    else retries used up
      Note over PP: outcome UNRESOLVED, pay-repair-v1 maker and checker tasks, hold kept, customer sees processing, daily status matching with the hub raises it at T+1
    end
  end
```

## 6. The bank profile

### 6.1 Structure

```mermaid
flowchart LR
  P["profiles/bank-a/profile.yaml<br/>version, market, currency, time zone, calendar"]
  TY["paymentTypes<br/>enabled types, allowed methods"]
  ME["methods<br/>proxy types, directory adapter"]
  RA["serviceLevels<br/>enabled flag, capability record (was rails)"]
  RU["rules/<br/>rows per rule set"]
  LE["holds<br/>pattern A or B, hold expiry (D-080)"]
  AD["acl and adapters<br/>ACL backend per bank system, adapter per port"]
  PR["processes/<br/>generated dispatcher, optional overrides"]
  TOOL["tools/apply-profile.sh<br/>validate, then submit through APIs"]
  PAYS["payments<br/>types, methods, service levels, holds"]
  ENG["payment-process<br/>rule sets, definitions"]
  HELM["Helm values<br/>ACL backend and adapter endpoints, secrets refs"]
  P --> TY & ME & RA & RU & LE & AD & PR
  TOOL -- "1. maker submits, checker approves" --> PAYS
  TOOL -- "2. rule and definition versions" --> ENG
  TOOL -- "3. hold settings" --> PAYS
  TOOL -- "4. ACL backend and adapter selection" --> HELM
  TY & ME & RA -. "read by" .-> TOOL
  RU & PR & LE & AD -. "read by" .-> TOOL
  classDef host fill:#E8F5E9,stroke:#2E7D32,color:#16231F
  classDef engine fill:#E0F2F1,stroke:#00796B,stroke-width:2px,color:#16231F
  classDef db fill:#FFF8E1,stroke:#F9A825,color:#16231F
  classDef obs fill:#ECEFF1,stroke:#546E7A,color:#16231F
  class P,TY,ME,RA,RU,LE,AD,PR db
  class TOOL obs
  class PAYS,HELM host
  class ENG engine
```

The profile is a source bundle in git and not a runtime store: at run time each fact has one owner (ADR-0007 option 6). `apply-profile.sh` validates the bundle before it submits anything:

- every type's methods resolve to an enabled directory;
- every enabled rail has a capability record, a deployed adapter endpoint and a rail subprocess;
- every rule set referenced exists;
- no combination of type, method and rail is left without a rail;
- mandatory money-safety stages (`pay-funds-reservation-v1` and the hub submission stage, ADR-0008; `pay-posting-v1` is no longer mandatory) stay enabled in non-test profiles.

Each change goes through the owner's maker-checker. The profile version is written on every case. The profile also carries `stageTimeouts`, `limitReservationTtl` and `coreSyncPoll` (section 3.4). Unattended runs in tests use the test checker identity (W90), which is disabled in production.

### 6.2 Example (bank-a, Singapore, abridged)

_Superseded by [`profiles/bank-a/profile.yaml`](../../profiles/bank-a/profile.yaml) and its schema [`profiles/schema/profile.schema.yaml`](../../profiles/schema/profile.schema.yaml) (ADR-0009): `paymentTypes` now name `creditorKinds` and `serviceLevel`, `methods` name their `plugin` and `provider`, and the posting and core sync stages and `standInCob` are gone. The example below is kept as history._

```yaml
profile: bank-a
version: 3
market: SG
currency: SGD
timeZone: Asia/Singapore
calendar: sg-banking
stages:
  pay-eligibility-v1:        { enabled: true }
  pay-account-validation-v1: { enabled: true }
  pay-anti-scam-v1:          { enabled: true }
  pay-limit-check-v1:        { enabled: true }
  pay-screening-v1:          { enabled: true }
  pay-authentication-v1:     { enabled: true }
  pay-funds-reservation-v1:  { enabled: true }   # mandatory
  pay-hub-submit-v1:         { enabled: true }   # mandatory (ADR-0008; was pay-route-and-execute-v1)
  pay-posting-v1:            { enabled: false }  # dropped, D-080
  pay-core-sync-v1:          { enabled: false }  # dropped, D-080
  pay-notify-v1:             { enabled: true }
features:
  duplicateCheck: true
  coolingOff: true
  scamSignals: true
  moneyLock: true
  standInCob: false        # stand-in is the bank's (core or hub), ADR-0008
  amlMonitoringFeed: true
  inboundReturns: true
  recalls: true            # recall request to the hub; the hub sends camt.056
paymentTypes:
  SG_INTERNAL_OWN: { family: payment-order, methods: [ACCOUNT_SG], disabledStages: [pay-screening-v1] }
  SG_P2P:         { family: payment-order, methods: [ACCOUNT_SG, PAYNOW_MOBILE, PAYNOW_NRIC, PAYNOW_UEN, SGQR] }
  SG_BILL:        { family: payment-order, methods: [BILLER_REF] }
  SG_INBOUND_CREDIT: { family: payment-inbound-credit }   # alert on the hub credit advice only
  SG_XB_PAYNOW:   { family: payment-order, methods: [XB_PROXY], limits: { daily: { currency: SGD, amountMinor: 100000 } } }  # D-078, cap VERIFY per corridor
  SG_SWIFT_OUT:   { family: payment-order, methods: [IBAN_BIC], fxQuote: required }  # D-078
methods:
  PAYNOW_MOBILE:  { directory: hub }               # proxy lookup through payment-hub-acl
  SGQR:           { decoder: sgqr, directory: hub }  # decode in payments
serviceLevels:          # ADR-0008: the hub chooses the scheme; was rails
  ONUS:           { enabled: true,  currencies: [SGD], hours: always, nameCheck: true }
  INSTANT:        { enabled: true,  currencies: [SGD], maxAmount: { currency: SGD, amountMinor: 20000000 },
                    hours: always, statusQuery: true, hubStatusTimeout: PT20S, resolutionDeadline: PT30M }
  XB_PAYNOW:      { enabled: true,  currencies: [SGD], hours: always, statusQuery: true,
                    hubStatusTimeout: PT60S, resolutionDeadline: PT60M }
  SWIFT:          { enabled: true,  currencies: [SGD, USD], hours: sg-banking, statusQuery: true,
                    hubStatusTimeout: P2D, resolutionDeadline: P5D }   # business days
  # GIRO and HIGH_VALUE: see the payment flow design section 6 rule 7 for defaults
holds:                  # D-080: thin register in payments; no ledger
  pattern: A            # A: the hub checks funds (default); B: channel hold through core-acl for orders that wait
  expiry: { instant: PT24H }   # pattern B: must exceed the resolution deadline and 2 x hubPendingDeadline
closeOfBusiness: { policy: REJECT }   # D-081: hub availability answer, REJECT or QUEUE; stand-in is the bank's
hubSubmission:          # D-083; validUntil is a receipt deadline, not an execution deadline
  validUntil: { instant: PT15M, xbPaynow: PT15M, swift: executionDateCutOff, giro: executionDateCutOff, highValue: executionDateCutOff }
  validUntilCapsAtFxQuoteExpiry: true # cross-border: never later than the FX quote's expiry
  clockSkewGrace: PT60S               # "not found" is read only after validUntil plus this
  hubPendingDeadline: closeOfBusinessEnd+PT30M   # PDNG (stand-in): replaces the status timer while pending
  # "not found" is final only if the backend declares honoursValidUntil; otherwise repair
acl:                    # D-079: one ACL per bank system, backend chosen here
  core:       { service: core-acl,        backend: simulated }   # later: t24, finacle, ...
  paymentHub: { service: payment-hub-acl, backend: simulated }   # later: aci, ...
adapters:
  screening: screening-mock
  fraud: fraud-mock
  notification: notify-mock
  partySource: customer-local
  billerDirectory: local
processes:
  historyLevel: audit
  retentionDays: 30
  repairSla: P1D
```

### 6.3 Rule sets in the profile

| Rule set | Subprocess | Keyed on |
|---|---|---|
| `pay-eligibility` | eligibility | type, channel, segment, KYC state |
| `pay-account-validation` | account validation | type, method, product code, mandate type |
| `pay-payee-confirmation` | account validation | method |
| `pay-cooling-off` | anti-scam | type, device age, payee age |
| `pay-duplicate-check` | anti-scam | type, party, payee, currency, amount, window |
| `pay-scam-signals` | anti-scam | type, amount, payee age, balance ratio, velocity, hour |
| `pay-limits` | limit check | type, channel, segment |
| `pay-screening` | screening | type, direction |
| `pay-step-up` | authentication | type, amount, payee newness, scam hint |
| `pay-fee-fx` | funds reservation | type, rail |
| `pay-rail-selection` | dispatcher | type, method, amount, currency, destination, availability |
| `pay-cutoff-value-date` | dispatcher | rail, calendar, time |
| `pay-unknown-resolution` | unknown outcome | rail |
| `pay-repair-actions` | repair | case state, amount |
| `pay-notification` | notify | type, event, customer threshold |
| `pay-reason-mapping` | parent (`reject-order`) | HORUS reason code to channel code and message key, per tenant language |

## 7. Onboarding a second bank with zero change to the parent

Bank B is a second Singapore bank on a different core, with lower limits and a real screening provider. Onboarding it takes these steps:

1. Create `profiles/bank-b/` from `bank-a`. Change the rule rows (limits, step-up threshold, cooling-off window), set `acl.core.backend` to its core's backend (for example `finacle`), `adapters.screening: screening-<provider>` and the GL mapping.
2. Deploy what it needs as Helm releases: `core-acl` with that backend enabled, and the screening adapter.
3. Run `tools/apply-profile.sh bank-b`. It creates the tenant's payment types, rail capabilities and rule set versions, deploys the same `payment-order`, `payment-inbound-credit` and sixteen subprocess definitions into tenant `bank-b`, and generates the dispatcher for its enabled rails.
4. Run the acceptance pack with `TENANT=bank-b`. The test `SecondBankZeroChangeTest` asserts that the deployed parent definitions are byte-identical to bank-a's.

**Override and base upgrade.** A tenant override has the same key as the HORUS base, so approving a newer base version retires the override (engine gap EG-3), and the tenant would silently run the base. Three rules prevent it:
1. An override records `baseVersion` and a contract hash in its header.
2. A base release of subprocess X is never deployed alone into a tenant that has an override of X. `apply-profile.sh` deploys the override, rebased on the new base, as the latest version. The tenant never runs a window on the plain base, so a bank-specific control is not skipped.
3. CI fails a base release when any profile in `profiles/` holds an override with a stale `baseVersion`, unless the same pull request rebases it. The rebased override must pass the subprocess contract tests (W01).

| Part | May change for a bank | How |
|---|---|---|
| Parent definitions `payment-order`, `payment-inbound-credit` | **No** | Same file, deployed into each tenant |
| Subprocess definitions | Only as a tenant-specific version with the same key and contract that passes the contract tests (ADR-0007 D4 item 3) | Profile `processes/overrides/`, maker-checker |
| Hub submission stage `pay-hub-submit-v1` | No; generated only when a tenant has more than one execution target (ADR-0008) | `apply-profile.sh` from `serviceLevels` |
| Rule rows | Yes | Profile `rules/`, Rule Engine maker-checker |
| Payment types, methods, service-level capabilities | Yes | Profile, `payments` maker-checker |
| Hold pattern and expiry (D-080); GL mapping is the bank's (ADR-0008) | Yes | Profile, `payments` maker-checker |
| ACL backends (core, payment hub) and adapters (screening, fraud, notification) | Yes: choose one, or add a new ACL backend or adapter service | Profile `acl.*.backend` and Helm values; a new ACL backend implements the HORUS contract (`/core/v1`, `/hub/v1`) and declares its capability matrix (ADR-0008) |
| Service code (`payments`, `customer`, `iam`, ACLs, BFFs) | **No** | Only through new HORUS versions, available to every bank |

## 8. Plugging in a method, a service level or a hub

Rails are not plug-ins of the digital bank any more (ADR-0008); the bank's hub connects to the schemes. Three things can still be added without touching the parent processes:

| Part | What it is | Owner | Deployed |
|---|---|---|---|
| `payment-hub-acl` backend | One ACL service, `adapters/payment-hub-acl`, with one backend per hub family selected by `acl.paymentHub.backend` (the MVP has `simulated`; for example `aci` later). The ACL implements `/hub/v1` (submit, status, cancel, recall request, proxy lookup, FX quote, availability, events), each backend maps the canonical model to the hub's API and hub reason codes to canonical codes, declares its capability matrix (ADR-0008), and passes the hub ACL test kit in `libs/adapter-sdk`; the ACL keeps a message log keyed by `paymentId` and UETR. A remittance partner can be another backend (D-078) | ACL team | Its own image and Helm chart, egress zone and mTLS identity |
| Service level | A profile entry `serviceLevels.<code>` (for example `INSTANT`, `GIRO`, `HIGH_VALUE`, `XB_PAYNOW`, `SWIFT`) with its capability record, plus rule rows for `pay-hub-routing` and `pay-limits` | Bank configuration | `apply-profile.sh` |
| Method | A profile entry `methods.<code>` with its decoder (in `payments`) and directory (the hub's proxy lookup) | Bank configuration | `apply-profile.sh` |

`payments` reaches `payment-hub-acl` through one `PaymentHubPort` HTTP client. Because the ACL speaks `/hub/v1` whatever its backend, a new hub needs no `payments` code.

**Worked example: VietQR for a Vietnamese bank (bank C).** The bank's hub connects to NAPAS 247 [VERIFY]. HORUS adds a VietQR decoder module in `payments` (EMVCo payload with the VietQR tags), a profile `profiles/bank-c/` (`currency: VND`, methods `ACCOUNT_VN` and `VIETQR` with `directory: hub`, service levels `ONUS` and `INSTANT`), rule rows in VND and Vietnamese wording, and, if bank C's hub is a family HORUS does not yet support, one new backend in `payment-hub-acl`. No rail adapter and no rail subprocess are written.

**Overseas payments for bank-a (D-078).** Two payment types over one `payment-order` definition: `SG_XB_PAYNOW` (PayNow links to UPI, DuitNow and PromptPay; instant; daily corridor cap default S$1,000 in the profile [VERIFY per corridor]; foreign proxy lookup through the hub) and `SG_SWIFT_OUT` (beneficiary name, structured address, account or IBAN, BIC or local clearing code, charge bearer, purpose). Both take a firm FX quote through `POST /hub/v1/fx-quotes` before the customer confirms, carry the quote id into the order, re-quote on expiry, and supply originator data from KYC. The hub prices, screens, routes, settles and tracks. No FX posting legs are booked in the digital bank.

**The overseas creditor is bound by a keyed digest (ADR-0014).** At accept, payment-process normalises the creditor once (NFC, edge spaces trimmed, control and format characters refused) and makes `OVERSEAS1:<kid>:<HMAC-SHA256>` under the tenant's versioned key over a fixed grammar that also carries tenant, payment id and type. It sends the creditor and the digest to payments. Payments recomputes the digest from the bytes it received, refuses a mismatch (422 `CREDITOR_BINDING_MISMATCH`), stores it, and uses the stored value as the step-up binding at sign. The order and its quote are immutable after that (V48 triggers). A missing key is 503 at accept, create and sign; there is no fallback to a plain account binding. The digest is on the service-to-service creditor read only; the case read never carries it.

## 9. Numbers

Assumptions are marked [A]. They are planning estimates, not measurements.

| Item | Estimate |
|---|---|
| Engine instances per outbound payment (happy path, step-up needed) | 1 parent + 12 children (eligibility, validation twice, anti-scam, limit, screening, authentication, reservation, dispatcher, rail, posting, notify) = **13**; POC: 1 |
| Remote steps per PayNow payment | create, party facts, debit facts, mandate, proxy confirm, controls, device, payee, counter, screen, pending-auth, recheck debit, recheck credit, hold, execute, post, complete, alert = **18** |
| Jobs per payment | 12 call results + 18 remote steps + 2 timers = **32** |
| Added wait per job at an idle poller | Up to `poll-interval`. Default 1 s means up to 32 s: **not acceptable** (engine gap EG-7). W04 is a measured gate, not only a setting. At **50 ms**, at most 1.6 s and about 0.8 s on average; under load the poller does not pause |
| Pre-authorisation segment (stages 1 to 5: 5 calls, 9 remote steps) | 14 jobs x (25 ms average wait + 20 ms p99 HTTP + 5 ms TX) = **about 0.7 s**, inside the 1.5 s budget of the review [A] |
| End to end after signing (hold, FAST, post) | Hold 0.35 s (core 300 ms) + FAST answer about 2 s [A] + post 0.35 s + 6 jobs x 50 ms = **about 3 s**, inside the 20 s rail timer |
| Inbound answer to the scheme (the Kafka and outbox hop and the process start are not in this figure; spike W81b measures them and gate W67c enforces the p99) | Validation (3 remote steps) + screening (1) + accept: 6 jobs x 50 ms + 4 x 20 ms + core facts 300 ms = **about 0.7 s** [VERIFY FAST receiving timeout] |
| Database transactions per payment in `payment-process` | About 2 per remote step + 1 per call result + start = **about 50**, about 3 ms each = 150 ms of connection time |
| At 100 payments a second (10x a busy demo bank [A]) | 50 x 100 = 5,000 TX/s x 3 ms = **15 busy connections** on average. 2 replicas with a pool of 20 each give a p99 burst headroom of about 2.6x. Poll load: 2 replicas x 20 polls/s = 40 cheap `SKIP LOCKED` queries/s |
| Instance and history rows | 13 instances and about 250 history rows per payment [A]. At 500,000 payments a day [A]: 6.5 M instances and 125 M history rows a day. Daily partitions, 30-day hot retention, then archive, plus a lower history level for straight-through children: **decision needed before production** |
| Lock contention | The parent row is locked per step, and only by that payment. The limit counter row is per party, type and day, so contention is per customer and negligible. GL hot accounts (L-2320) are the Ledger's concern: sharded or batched GL legs (ADR-0004) |
| Kafka | About 14 events per payment (order states, holds, journal, rail) = 1,400 events/s at 100 payments a second, within one 3-broker cluster |

### 9.1 Hub wait: tick, beat and load (#285)

`pay-hub-submit-v1` waits for `payments.order.settled.v2` or `failed.v2`. Engine 1.0.0 takes literal timers only, so the subprocess has two literal **beats**: 5 s, or 1 minute while the hub reports the order pending (PDNG). On each beat a local step (no call, one engine transaction) checks whether the tenant's **tick** has passed since the last read, and only then reads the order from `payments`. Defaults, overridable per bank under `payment-process.hub-wait.tenants.<tenantId>`: `tick` 10 s (also the spacing of the status queries, as in the payment flow design's timeouts), `pending-tick` 1 minute, `status-timeout` 20 s, `max-queries` 3, `pending-deadline` 30 minutes. A tick shorter than its beat is rounded up to the beat. An order that was never submitted (`submittedAt` empty) goes to repair with `HUB_NOT_SUBMITTED` after `status-timeout`: nothing is queried and nothing is resubmitted (D-082). The decided end terminates the subprocess, so a submit step still retrying is cancelled.

Every setting has a ceiling, checked for the defaults and every bank at startup, so a typo such as `PT30D` for `PT30M` cannot keep an order (and the customer's held funds) out of repair: `tick` and `pending-tick` at most 5 minutes, `status-timeout` at most 10 minutes, `pending-deadline` at most 24 hours, `max-queries` at most 10; the tick may not exceed the status timeout, nor the pending tick the pending deadline. The policy always belongs to the tenant of the token that started the case; no process variable picks it.

Runbook note: a submit call that is still in flight when `status-timeout` passes sends the order to repair as `HUB_NOT_SUBMITTED`, although the hub may still accept it. Nothing is resubmitted, so this is safe, but repair must query the hub by `uetr` before any manual action (#368 tracks fencing the late submission).

```mermaid
flowchart LR
  F["fork: submit once<br/>and arm the wait"] --> R{"race<br/>settled, failed, beat"}
  R -- "beat (5 s, or 1 min if PDNG)" --> D{"tick due?<br/>local, no call"}
  D -- "no" --> P{"pending?"}
  D -- "yes" --> C["read the order<br/>query when due"]
  C --> W{"decided?"}
  W -- "WAIT" --> P
  P --> R
  W -- "SETTLED, FAILED, REPAIR" --> E(("terminate"))
  R -- "settled or failed event" --> E2(("end"))
```

Load, at the design point of 100 payments a second [A]. Waiting orders follow Little's law: 30 s in flight during a hub brownout gives 3,000 waiting orders; a one-hour stand-in at night with 10 payments a second arriving [A] gives up to 36,000 pending orders.

| Situation | Before (#282: read every 5 s) | After, defaults | Where the cost lands |
|---|---|---|---|
| Normal day, settled by event in 2 to 10 s [A] | One read at 5 s for orders still waiting, about half [A]: about 50 reads/s | The same: the first beat always reads; the tick only spaces the later reads | `payments` |
| Brownout, 3,000 waiting | 600 order reads/s, 600 remote jobs/s | 300 reads/s (tick 10 s); 600 beats/s, each one local transaction of about 3 ms: about 2 busy connections | reads on `payments`, beats on `payment_process` |
| Stand-in, 36,000 pending | 7,200 reads/s, 7,200 remote jobs/s | 600 reads/s (pending tick 1 min); 600 beats/s (slow beat 1 min) | same |
| A bank tuned to `tick` 30 s, brownout | 600 reads/s | 100 reads/s; beats unchanged | same |

The remaining cost is the 5-second beat of a non-pending wait. Removing it needs timer durations from expressions in the Process Engine, so the beat could follow the tenant's tick; until then a beat that is not due costs one local transaction and no call.

## 10. Impact

### 10.1 Components and ports

```mermaid
flowchart LR
  subgraph PPS ["payment-process"]
    IN["adapter.in.web, adapter.in.events<br/>commands, rail outcomes, inbound starts"]
    ENGB["Process Engine and Rule Engine<br/>2 parents, 16 subprocesses, 15 rule sets"]
    STEPS["adapter.in.process<br/>step handlers per subprocess"]
    OUTP["port.out: PaymentsPort,<br/>CustomerPort, IamPort, ScreeningPort, FraudPort"]
  end
  subgraph PAYS ["payments"]
    PAYC["order, counters, controls, types,<br/>billers, hold register (D-080), status matching"]
    RAILP["PaymentHubPort, ProxyDirectoryPort,<br/>BillerDirectoryPort"]
    COREP["CorePort"]
  end
  subgraph CUSS ["customer"]
    CUSC["party facts, mandates, payees, alerts"]
    NOTP["NotificationPort, PartySourcePort"]
  end
  IAMS["iam<br/>step-up, device facts"]
  RF["payment-hub-acl<br/>/hub/v1 to the bank hub"]
  SCR["screening adapter API<br/>mock server"]
  NOTM["notify adapter API<br/>mock server"]
  CORE["core-acl /core/v1<br/>simulated backend (mock core)"]
  IN --> ENGB --> STEPS --> OUTP
  OUTP -- "1. orders, counters, controls, proxy confirm" --> PAYC
  OUTP -- "3. party facts, payees, alerts" --> CUSC
  OUTP -- "4. device facts" --> IAMS
  OUTP -- "5. /screening/v1" --> SCR
  PAYC --> RAILP
  RAILP -- "6. /hub/v1" --> RF
  PAYC -- "2. holds, account facts" --> COREP
  COREP -- "7. /core/v1" --> CORE
  CUSC --> NOTP
  NOTP -- "8. /notify/v1" --> NOTM
  classDef host fill:#E8F5E9,stroke:#2E7D32,color:#16231F
  classDef engine fill:#E0F2F1,stroke:#00796B,stroke-width:2px,color:#16231F
  classDef external fill:#F3E5F5,stroke:#6A1B9A,color:#16231F
  class IN,STEPS,OUTP,PAYC,RAILP,COREP,CUSC,NOTP,IAMS host
  class ENGB engine
  class RF,SCR,NOTM,CORE external
```

Every port model is a capability, not a technology (ADR-0002, HEX rules). No arrow reaches another service's database.

### 10.2 Service catalogue impact

**No new service. The MVP is nine services** (after ADR-0008: `payment-hub-acl` replaces `rail-fast`; D-080 removes `ledger`) (the ops-floor decision of 28 Nov 2026 confirms this). The screening and notification mock servers are test systems in `libs/adapter-sdk/mock-servers/`, like the mock core behind the `simulated` backend of `core-acl` (D-079).

| Service | New modules or capabilities | New or changed APIs | New events |
|---|---|---|---|
| `payment-process` | 2 parents + return handling, 16 subprocesses with `stageEnabled`/`SKIPPED` toggle contract, 16 rule sets (`pay-duplicate-check`), step handlers, `ScreeningPort` and `FraudPort`, rail capability and payment-type read models, `attempts` and `reservations` on the case, stage timeouts, scheduled payment wait timer, profile `historyLevel`; daily partitioning after the MVP | `GET /process/v1/payments/{id}` returns `stage` and the order status read through from `payments`; `GET /process/v1/payments/{id}/trace`; inbound starts from events | Consumes `payments.inbound-credit.received.v1`, `payments.order.*.v1` only (D-082; `ledger.core-sync.*.v1` dropped, D-080), `payments.rail-capability.activated.v1` |
| `payments` | Atomic limit counters per type; duplicate payment fingerprint check; controls (kill switch, operator block applied at once and approved afterwards, lapsing); rail capability registry; `RailPort` per adapter; `ProxyDirectoryPort`; biller settlement mode (on-us or FAST); inbound credit record; status enquiry; `pacs.004` return application and four-eyes `camt.056` recall; scheduled payment store and due trigger; minimal recon of executions against the FAST cycle report; after the MVP, the MAS Notice 626 AML monitoring feed | `GET /api/v1/accounts/{id}/facts` (owner, product, status, restrictions; read from `core-acl`, #355); `POST /api/v1/limit-reservations` and `:release` (by id or by key), with an expiry sweep; `POST /api/v1/payment-orders:duplicate-check`; step handlers `create-order`, `reject-order`, `complete-order` and the `payment.authorised` endpoint; `GET /api/v1/payment-controls/{partyId}`; `GET /api/v1/proxy-lookups/{lookupId}`; `GET /api/v1/fast-participants/{bankCode}`; `GET`, `POST /api/v1/rail-capabilities` with maker-checker; `POST /api/v1/payment-orders/{id}:status-enquiry` and `:recall`; `POST /api/v1/inbound-credits/{id}:accept` and `:reject`; scheduled order endpoints | `payments.order.{status-unknown,expired,authorisation-requested,scheduled,returned}.v1`, `payments.inbound-credit.{received,accepted,rejected}.v1`, `payments.rail-capability.activated.v1`, `payments.control.*.v1`, `payments.aml-monitoring.v1` (after the MVP) |
| `ledger` (**dropped, D-080**; nothing below is built for the digital bank. Hold expiry and Money Lock requests move to the register (sanctions freezes are the hub's and core's) in `payments` calling `core-acl`; the rest is parked for model F) | Hold expiry with sweep and extend; freeze hold type; Money Lock tranches; posting schemes per rail (`RETURN_CLEARING`); suspense (A-1910, L-2910); core sync state and `queryPosting`; close-of-business policy per tenant (`REJECT` or `STAND_IN` with catch-up sync); minimal and `camt.053` statement recon (sub-ledger to core, hold and suspense ageing) | `GET /api/v1/accounts/{id}/facts` (status, product, restrictions, masked name, money-lock exclusion); `POST /api/v1/accounts/{id}/money-locks` and four-eyes release; `POST /api/v1/holds/{id}:extend`; release by key; `POST /api/v1/postings` with `postingScheme`; `POST /api/v1/recon/statements`; `GET /api/v1/recon/breaks` | `ledger.hold.expired.v1`, `ledger.posting.suspended.v1` |
| `customer` | Party eligibility facts (status, KYC, restriction flag, segment); account relationships and mandates; payee facts (added at, third party); alerts module with `NotificationPort`; high-risk activity alerts to old and new contacts; after the MVP, a scam and dispute report case store with a 21-business-day SLA timer | `GET /api/v1/parties/{id}/payment-facts`; `GET /api/v1/parties/{id}/account-relationships/{accountId}`; `GET /api/v1/payees/{id}/facts`; `POST /api/v1/alerts`; `POST /api/v1/disputes` (after the MVP) | `customer.alert.{sent,failed}.v1`, `customer.contact.changed.v1`, `customer.dispute.opened.v1` (after the MVP) |
| `iam` | Device binding facts for cooling-off | `GET /api/v1/parties/{id}/devices/{deviceId}/facts` (activated at) | `iam.device.activated.v1` (alerts) |
| `payment-hub-acl` (replaces `rail-fast`, ADR-0008) | Submit, status query, cancel, recall request, proxy lookup and name, FX quote, availability; hub events for acknowledged, accepted, pending, sent, settled, rejected, returned, recall answered and credit received; `validUntil` on submit (D-083); inbox, message log and outbox. No scheme messages: `pacs.*` and `camt.*` stay in the bank's hub | `POST /hub/v1/payment-orders`, `GET /hub/v1/payment-orders/{endToEndId}`, `:cancel`, `:recall`, `POST /hub/v1/proxy-lookups`, `POST /hub/v1/fx-quotes`, `GET /hub/v1/availability` | `payment-hub.payment.{acknowledged,accepted,pending,sent,settled,rejected,returned}.v1`, `payment-hub.recall.answered.v1`, `payment-hub.credit.received.v1` |
| `customer-bff` | Money Lock self-service proxy and status | `GET`, `POST /v1/accounts/{id}/money-locks` | none |
| `payments-bff` | Method list per tenant; kill switch; scheduled payment proxy | `GET /v1/payments/methods`; `PUT /v1/payments/controls` (exists) | none |
| `backoffice-bff` | Repair queue with four-eyes actions; operator blocks; recon breaks view; dispute and scam report queue | `GET /v1/payments/{id}/trace`; `GET /v1/repairs`, `POST /v1/repairs/{taskId}:propose` and `:approve`; `GET /v1/recon/breaks`; `GET /v1/disputes` | none |

### 10.3 Contract-test impact

| Edge (consumer to provider) | Kind | New contracts |
|---|---|---|
| `payment-process` to `customer` | Spring Cloud Contract (HTTP) | `party_facts_ok`, `party_facts_kyc_overdue`, `relationship_owner`, `relationship_no_mandate`, `payee_facts_new`, `alert_created` |
| `payment-process` to `iam` | Spring Cloud Contract (HTTP) | `device_facts_recent`, `device_facts_old` |
| `payment-process` to `payments` | Spring Cloud Contract (HTTP) | Order lifecycle (listed in contract-testing.md as left for the MVP), `limit_reserve_ok`, `limit_reserve_exceeded`, `limit_release`, `controls_frozen`, `proxy_lookup_confirmed`, `execute_sent`, `status_enquiry`, `inbound_accept` |
| `payments` to `core-acl` (replaces `payment-process` to `ledger`, D-080) | Core ACL test kit (`/core/v1`), run against every backend | `account_read`, `place_hold`, `place_hold_insufficient_funds`, `query_hold_by_reference`, `release_hold`, `core_unavailable` |
| `payment-process` to screening adapter API | Adapter test kit against the mock, with WireMock in CI | `clear`, `possible_hit`, `true_hit`, `unavailable` |
| `payments` to `payment-hub-acl` | Hub ACL test kit (`/hub/v1`), run against every backend of `payment-hub-acl` (replaces the rail adapter test kit, ADR-0008) | `order_accepted`, `order_rejected_at_submit`, `submit_timeout`, `status_settled`, `status_pending`, `status_not_found`, `status_not_found_after_valid_until`, `proxy_lookup_masked`, `fx_quote_valid`, `recall_requested` |
| `customer` to notification adapter API | Adapter test kit against the mock | `sms_sent`, `email_sent`, `delivery_failed` |
| `payment-hub-acl` to `payments`, `payments` to `payment-process` and `payments-bff` | Spring Cloud Contract messaging (Kafka) | `payment-hub.payment.{acknowledged,accepted,pending,sent,settled,rejected,returned}.v1`, `payment-hub.credit.received.v1`, `payments.order.*.v1`, `payments.hold.*.v1` |
| Parent to each subprocess | Subprocess contract kit (engine test kit in `payment-process`) | One test per outcome value in section 4; it also runs against tenant overrides |
| Profile bundle | `apply-profile.sh --check` in CI | Schema valid; combination check; parent unchanged across profiles |

All provider-side contracts run in the one slim Java leg per pull request (fast mode). `api/check-contracts.sh` runs when an OpenAPI or AsyncAPI file changes.

## 11. Work breakdown for the delivery lead

> **Re-plan after ADR-0008 (8 Dec 2026).** Obsolete for the digital bank (the bank's hub does them): W38a, W38b, W40, W41a, W41b, W41c, W42 (SGQR decode moves to `payments`; PayNow lookup goes through the hub), W44, W57, W63, W64, W66, W67a, W67b, W67c, W78a, W81a, W81b, W107a, W108a, W109. Dropped with the Ledger (D-077, decided by D-080; Money Lock W103a becomes a core lien request through `payments` and `core-acl`): W45, W46, W47, W48b, W48c, W49, W65, W68, W78c, W99, W103a, W106a, W106b. Changed: W05 (canonical order in `payment-hub-acl.yaml`), W35a, W35b, W88 (service-level capability record instead of the rail registry), W36 (`PaymentHubPort` instead of `RailPort`), W37 (`pay-hub-routing`), W43 (submit command and hub outcome events), W61b and W61c (no retry into the hub submission stage: a payment is submitted once, ever, clarification of D-082; repair releases, resolves with hub evidence or raises a case to the bank; no pacs.004 or suspense actions; W61c becomes the "no resubmission" test of section 4), W69 (status matching with the hub instead of the FAST cycle report), W107b (apply the hub's return event; no return-clearing posting), W108b (recall request to the hub). New items for the delivery lead to create: the hub ACL contract and test kit, the hub simulator, `pay-hub-submit-v1`, the hub event consumer in `payments`, and the status matching job. After the MVP (23 Dec 2026): W104 (#207), W105a (#208), W105b (#209), W110 (#217). The table below is kept as written on 28 Nov 2026 for traceability.

Each id is one issue, sized for about one day of one engineer. "Needs" lists the ids that must merge first. An id with a letter (`W16a`) was split so that each part touches one service. The last column is the slice. Slices are built in order, and the work inside a slice runs in parallel.

| Slice | Name | What exists when it is done |
|---|---|---|
| 0 | Walking skeleton | An on-us transfer runs through the parent and six children (eligibility, validation, funds reservation, dispatcher with the on-us rail, posting, notify), with seed data and an acceptance test. Parent and children meet in the first slice, not the last |
| 1 | Stages | Anti-scam, limits, screening, authentication, re-validation and stage toggles (`SKIPPED`) are added to the parent one by one |
| 2 | FAST | The rail registry, the FAST adapter, the generated dispatcher, core sync, and the wait pattern of section 3.4 |
| 3 | Failure paths | Stage timeouts, compensation, unknown outcome, repair and its retry rule, the trace |
| 4 | Inbound | The inbound parent and its subprocesses |
| 5 | Proof | Bank profile, second bank, reconciliation, full acceptance and the scripted demo |
| 6 | Singapore production and stage toggles | Duplicate warning, enriched scam scoring and `FraudPort`, Money Lock, MAS Notice 626 AML feed, 24x7 dispute/scam report, 24x7 COB Stand-In, inbound `pacs.004` returns, outbound `camt.056`/`camt.029` recalls, `camt.053` third reconciliation match, child history level + partitioning, and scheduled payment |

The foundation and spike items of slice 0 go in the first batch. W79, W80, W81a and W81b are spikes: each ends in a written result in section 3.4 or ADR-0007, and the work that needs it waits for that result. W79 and W80 are done (engine 1.0.0, results in `spikes/`); W81a and W81b are open.

### 11.1 Foundation (`payment-process`, `payments`, `libs`)
| Id | Item | Service | Needs | Slice |
|---|---|---|---|---|
| W01 | Subprocess contract kit and BPMN lint rules (incl. the override rule of section 7) | payment-process | none | 0 |
| W02 | Deterministic step keys `paymentId:subprocess:step:occurrence`, and replay test | payment-process | none | 0 |
| W03a | Case model in the process: stage, `attempts`, the stage results `limit`, `reserve`, `screen` started as empty maps by the launcher | payment-process | none | 0 |
| W03b | Order state machine, 13 statuses, in the order module | payments | none | 0 |
| W04 | Job poll interval 50 ms, with a measured gate: p99 of a 12-child payment under 2 s on the CI profile, reported | payment-process | none | 0 |
| W05 | Canonical PaymentInstruction in rail-adapter.yaml | libs/adapter-sdk | none | 2 |
| W79 | Spike S-1 (done): message arming. Result: no buffering, so fork-then-arm is required and the consumer retries (section 3.4) | payment-process | W01 | 0 |
| W80 | Spike S-2 (done): `reservations` input mapping. Result: object expressions arrive as text, so a local `build-reservations` step builds the map (section 4) | payment-process | W01, W03a | 0 |
| W81a | **Superseded by ADR-0008 / D-076; replaced by: payment-hub-acl and its `simulated` backend: inbound credit advice event only.** Was: Spike S-3, rail side: the inbound Kafka event and the outbox write that publishes it, with a latency probe | payment-hub-acl (was rail-fast) | W04 | 4 |
| W81b | Spike S-3, process side: from the outbox event to a started parent and its answer. Writes the measured inbound latency | payment-process | W04, W81a | 4 |
| W82 | Step handlers `create-order`, `reject-order`, `complete-order` (the parent's own service tasks) | payments | W03b | 0 |
| W83 | `payment.authorised` correlation endpoint and event, bound to the order | payments | W82 | 1 |
| W84a | Tenant context, callee side: the check that the calling service identity may act for the `X-Tenant-Id` header, rejecting a mismatch (section 4) | libs | none | 0 |
| W84b | Tenant context, caller side: step handlers send the client-credentials token and `X-Tenant-Id` from the instance (section 4) | payment-process | W01, W84a | 0 |
| W100 | Stage toggle envelope `stageEnabled`, `SKIPPED` entry gateway across toggleable subprocesses, parent forward routing on `SKIPPED`, and `apply-profile.sh --check` mandatory-stage guard | payment-process | W01, W06a | 1 |

### 11.2 Eligibility
| Id | Item | Service | Needs | Slice |
|---|---|---|---|---|
| W07 | Party payment facts API: status, KYC, segment | customer | none | 0 |
| W08 | Rule set pay-eligibility with E1 to E4 rows | payment-process | none | 0 |
| W09 | Subprocess pay-eligibility-v1 | payment-process | W01, W07, W08 | 0 |

### 11.3 Account validation
| Id | Item | Service | Needs | Slice |
|---|---|---|---|---|
| W10 | Account facts API: status, product, restrictions | ledger | none | 0 |
| W11 | Account relationship and mandate lookup | customer | none | 0 |
| W12 | Proxy lookup record confirmed by lookupId | payments | none | 1 |
| W13 | FAST participant table and account formats | payments | none | 1 |
| W14 | Biller settlement mode, on-us or FAST | payments | none | 1 |
| W15 | Rule sets pay-account-validation and payee confirm | payment-process | none | 0 |
| W16a | Subprocess pay-account-validation-v1, on-us account number, scope FULL | payment-process | W01, W10, W11, W15 | 0 |
| W16b | pay-account-validation-v1: proxy, bank code and biller methods | payment-process | W16a, W12, W13, W14 | 1 |
| W16c | pay-account-validation-v1: scope RECHECK | payment-process | W16a | 1 |

### 11.4 Anti-scam controls
| Id | Item | Service | Needs | Slice |
|---|---|---|---|---|
| W17 | Device binding facts for cooling-off | iam | none | 1 |
| W18 | Payee facts: added at, third party flag | customer | none | 1 |
| W19 | Kill switch and operator blocks with lapse | payments | none | 1 |
| W20 | Rule sets pay-cooling-off and pay-scam-signals | payment-process | none | 1 |
| W21 | Subprocess pay-anti-scam-v1 | payment-process | W01, W17 to W20 | 1 |

### 11.5 Limits
| Id | Item | Service | Needs | Slice |
|---|---|---|---|---|
| W22 | Atomic limit counter per type and business day, with reservation expiry time and release by key | payments | none | 1 |
| W94 | Counter reservation expiry sweep: releases a reservation older than `limitReservationTtl` whose order is terminal and not completed, or never reached `SENT` | payments | W22, W03b | 3 |
| W23 | Rule set pay-limits per type, channel, customer | payment-process | none | 1 |
| W24 | Subprocess pay-limit-check-v1 | payment-process | W01, W22, W23 | 1 |

### 11.6 Screening
| Id | Item | Service | Needs | Slice |
|---|---|---|---|---|
| W25 | Screening adapter API and mock server | libs/adapter-sdk | none | 1 |
| W26 | ScreeningPort and HTTP adapter | payment-process | W25 | 1 |
| W27 | Freeze hold type for a true sanctions hit | ledger | none | 1 |
| W28 | Rule set pay-screening, fail closed on instant | payment-process | none | 1 |
| W29 | Subprocess pay-screening-v1 with four-eyes review | payment-process | W01, W26 to W28 | 1 |

### 11.7 Authentication
| Id | Item | Service | Needs | Slice |
|---|---|---|---|---|
| W30 | Rule set pay-step-up with type and payee triggers | payment-process | none | 1 |
| W31 | Subprocess pay-authentication-v1, 300 s timer, wait pattern of section 3.4 | payment-process | W01, W03a, W30, W79, W83, W98 | 1 |

### 11.8 Funds reservation
| Id | Item | Service | Needs | Slice |
|---|---|---|---|---|
| W32 | Hold expiry, extend, expiry sweep, and release by key | ledger | none | 0 |
| W33 | Close-of-business policy per tenant, reject | ledger | none | 0 |
| W34 | Subprocess pay-funds-reservation-v1 | payment-process | W01, W32, W33 | 0 |

### 11.9 Route and execute (rail plug-ins)
| Id | Item | Service | Needs | Slice |
|---|---|---|---|---|
| W35a | Rail capability registry with maker-checker | payments | W05 | 2 |
| W35b | Publish `payments.rail-capability.activated.v1` from the registry | payments | W35a | 2 |
| W88 | Consume the capability event into the read model in `payment-process` | payment-process | W35b | 2 |
| W36 | RailPort client per adapter endpoint | payments | W05, W35a | 2 |
| W37 | Rule sets pay-rail-selection and cut-off | payment-process | W88 | 2 |
| W38a | Dispatcher generator for pay-route-and-execute-v1 | tools | W01, W37 | 2 |
| W38b | Deploy the generated dispatcher per tenant through maker-checker, with a regenerate-on-rail-change check | payment-process | W38a, W39, W44 | 2 |
| W39 | Subprocess pay-rail-onus-v1 (ledger creditor re-check, booking is the posting) | payment-process | W01, W10 | 0 |
| W40 | Rail adapter test kit for /rail/v1 | libs/adapter-sdk | W05 | 2 |
| W41a | **Superseded by ADR-0008 / D-076; replaced by: payment-hub-acl: `POST /hub/v1/payment-orders` returns 202 ROUTED.** Was: rail-fast: pacs.008 out, `POST /rail/v1/credit-transfers` returns 202 SENT | payment-hub-acl (was rail-fast) | W05, W40 | 2 |
| W41b | **Superseded by ADR-0008 / D-076; replaced by: payment-hub-acl: hub status events (accepted, sent, settled, rejected).** Was: rail-fast: pacs.002 in, accepted and rejected events | payment-hub-acl (was rail-fast) | W41a | 2 |
| W41c | **Superseded by ADR-0008 / D-076; replaced by: `simulated` backend modes of payment-hub-acl: accept, reject with reason codes, timeout, late accept, settle, return, recall.** Was: FAST simulator modes: immediate answer, delayed answer, no answer, reject | payment-hub-acl (was rail-fast) | W41a | 2 |
| W42 | **Superseded by ADR-0008 / D-076; replaced by: SGQR decode in `payments`; PayNow lookup through `POST /hub/v1/proxy-lookups`.** Was: rail-fast: SGQR decode and PayNow CAS lookup | payment-hub-acl (was rail-fast) | W40 | 2 |
| W43 | Execute command and rail outcome events | payments | W36, W41b | 2 |
| W44 | Subprocess pay-rail-fast-v1 with rail timer, wait pattern of section 3.4 | payment-process | W01, W43, W79, W98 | 2 |

### 11.10 Posting and core sync
| Id | Item | Service | Needs | Slice |
|---|---|---|---|---|
| W45 | Posting schemes per rail and GL mapping | ledger | none | 0 |
| W46 | Suspense posting when core refuses after accept | ledger | W45 | 3 |
| W47 | Core sync state, queryPosting, sync status read and sync events | ledger | none | 2 |
| W48a | Subprocess pay-posting-v1: POSTED path, ONUS_TRANSFER and ONUS_BILL | payment-process | W01, W45 | 0 |
| W48b | pay-posting-v1: FAST_OUT and SYNC_PENDING | payment-process | W48a, W47 | 2 |
| W48c | pay-posting-v1: SUSPENSE path | payment-process | W48a, W46 | 3 |
| W49 | Subprocess pay-core-sync-v1: read first, then message or poll timer | payment-process | W01, W47, W79, W99 | 2 |

### 11.11 Notify and alerts
| Id | Item | Service | Needs | Slice |
|---|---|---|---|---|
| W50 | Notification adapter API and mock server | libs/adapter-sdk | none | 0 |
| W51 | Alerts module with NotificationPort | customer | W50 | 0 |
| W52 | High-risk activity alerts to old and new contact | customer | W51 | 5 |
| W53 | Rule set pay-notification | payment-process | none | 0 |
| W54 | Subprocess pay-notify-v1 | payment-process | W01, W51, W53 | 0 |

### 11.12 Compensation, unknown outcome and repair
| Id | Item | Service | Needs | Slice |
|---|---|---|---|---|
| W55 | Release limit counter by reservation id or by key | payments | W22 |1 |
| W56 | Subprocess pay-compensation-v1, reverse order, ids from the `reservations` map or keys derived for each stage that may have started | payment-process | W01, W32, W55 |1 |
| W57 | **Superseded by ADR-0008 / D-076; replaced by: payment-hub-acl: status query `GET /hub/v1/payment-orders/{endToEndId}`.** Was: rail-fast: pacs.028 status enquiry | payment-hub-acl (was rail-fast) | W41a | 3 |
| W58 | Status enquiry command and UNKNOWN state | payments | W43, W57 | 3 |
| W59 | Subprocess pay-unknown-outcome-v1. Tests (9 Dec 2026): a submit timeout during core end of day, then a query answering `PDNG`, returns `ROUTED`, waits on `hubPendingDeadline` and opens no repair item; a query answering `PDNG` after that deadline leaves the order `ROUTED` and opens a `STUCK_AT_HUB` case, not `UNKNOWN` | payment-process | W01, W32, W58 | 3 |
| W60 | Rule sets pay-unknown-resolution and repair actions | payment-process | none | 3 |
| W61a | Subprocess pay-repair-v1: maker and checker tasks, SLA escalation timer, outcomes | payment-process | W01, W60 | 3 |
| W61b | pay-repair-v1 actions (**changed 9 Dec 2026**): release, mark resolved with hub evidence, raise a case to the bank, and `RETRY_STAGE` into `pay-funds-reservation-v1` only, with the occurrence bump of section 4. Was: force complete, return, write to suspense and retry of any stage | payment-process | W61a, W56, W58 | 3 |
| W61c | **Rewritten 9 Dec 2026 (clarification of D-082):** no-resubmission test: a hub reject, then a repair item, offers no retry of the hub submission; the submit key still replays the rejection; a funds-reservation retry runs with a new occurrence. Was: a repair retry sending a second pacs.008 | payment-process | W61b, W44 | 3 |
| W62 | Repair queue and four-eyes actions in back office | backoffice-bff | W61a | 3 |
| W85 | Process trace API `GET /process/v1/payments/{id}/trace`: case, children by business key, order status, rule decisions | payment-process | W03a, W06a | 3 |
| W86 | Back-office trace page `GET /v1/payments/{id}/trace` (the Q4 default and the only cockpit link) | backoffice-bff | W85 | 3 |

### 11.13 Parent `payment-order`
| Id | Item | Service | Needs | Slice |
|---|---|---|---|---|
| W06a | Parent skeleton: create-order, eligibility, validation, reservation, a fixed dispatcher with the on-us rail only, posting, notify, complete or reject. Default flows go to a repair stub | payment-process | W01, W02, W03a, W82, W09, W16a, W34, W39, W48a, W54, W84a, W84b, W97 | 0 |
| W06b | Parent: add anti-scam, limits and screening, and the compensation call on refusal | payment-process | W06a, W21, W24, W29, W56 | 1 |
| W06c | Parent: add authentication and the re-validation (`occurrence` 2) | payment-process | W06a, W16c, W31 | 1 |
| W06d | Parent: add unknown outcome, core sync, the retry gateway and the real repair call | payment-process | W06a, W49, W59, W61b | 3 |
| W06e | Parent: stage timeout boundary on each call activity, profile `stageTimeouts`, and the crash-in-child test | payment-process | W06d, W94 | 3 |

### 11.14 Inbound credits
| Id | Item | Service | Needs | Slice |
|---|---|---|---|---|
| W63 | **Superseded by ADR-0008 / D-076; replaced by: none in the digital bank; the hub answers the scheme.** Was: rail-fast: inbound pacs.008 and pacs.002 answer | payment-hub-acl (was rail-fast) | W41b, W81b | 4 |
| W64 | Inbound credit record, accept and reject | payments | W63 | 4 |
| W65 | Inbound and unapplied posting schemes | ledger | W45 | 4 |
| W66 | **Superseded by ADR-0008 / D-076; replaced by: none in the digital bank; the hub returns unapplied credits.** Was: rail-fast: pacs.004 return for unapplied credit | payment-hub-acl (was rail-fast) | W63 | 4 |
| W67a | Parent payment-inbound-credit: validation, screening, accept or reject | payment-process | W16a, W29, W64, W81b | 4 |
| W67b | Inbound parent: posting, unapplied and the repair return | payment-process | W67a, W48a, W65, W61a, W66 | 4 |
| W67c | Inbound answer budget gate: measured p99 under the receiving-bank timeout | payment-process | W67b | 4 |

### 11.15 Reconciliation (minimal)
| Id | Item | Service | Needs | Slice |
|---|---|---|---|---|
| W68 | Sub-ledger to core match and ageing report | ledger | W47 | 5 |
| W69 | Executions to FAST cycle report match | payments | W43 | 5 |

### 11.16 Bank profile, tenant, seed data, demo and acceptance
| Id | Item | Service | Needs | Slice |
|---|---|---|---|---|
| W70 | Bank profile schema and apply-profile tool | tools | W35a, W38a | 5 |
| W71 | Profile bank-a as the Singapore default | profiles | W70 | 5 |
| W72 | Rule set pay-reason-mapping per tenant | payment-process | none | 5 |
| W73 | Method list per tenant in payments-bff | payments-bff | W70 | 5 |
| W74a | Second profile bank-b | profiles | W71 | 5 |
| W74b | Zero-change parent test `SecondBankZeroChangeTest` | tests | W74a, W89b, W90, W06d | 5 |
| W89a | Tenant and realm records for bank-b | iam | none | 5 |
| W89b | Tenant provisioning script: tenant records in payments, ledger, customer | tools | W89a | 5 |
| W90 | Test checker identity: a service account with the checker role, scoped to one tenant, audited, enabled only by a non-production flag, so `apply-profile.sh` runs unattended in tests | iam | none | 5 |
| W91a | Seed data for bank-a in customer: parties and payees | customer | none | 0 |
| W91c | Seed data for bank-a in ledger: accounts and limits for the W91a parties | ledger | W91a | 0 |
| W91b | Seed data for bank-b in customer | customer | W89b | 5 |
| W91d | Seed data for bank-b in ledger | ledger | W91b | 5 |
| W92 | Scripted payment demo: on-us, FAST, unknown and repair, second bank | demo | W93b | 5 |
| W93a | Skeleton acceptance: on-us transfer end to end, replay and refusal | tests | W06a, W91a, W91c | 0 |
| W93b | Full acceptance pack across the six paths of section 5, on both tenants | tests | W06e, W67c, W74b, W91b, W91d | 5 |
| W97 | Parent step `build-reservations`: local, no network, returns the map of the ids that exist; the compensation and repair calls pass `${instance.reservations}` (section 4) | payment-process | W03a, W80 | 0 |
| W98 | Consumer of `payments.order.*` correlates to the waiting catch, retrying 3 times over 5 s before it logs and drops (section 3.4) | payment-process | W01, W79 | 1 |
| W99 | Consumer of `ledger.core-sync.*` correlates to the waiting catch with the same retry (section 3.4) | payment-process | W01, W79, W47 | 2 |
| W96 | Raise EG-1 to EG-7 as issues on the engine project | engine project | none | 0 |

### 11.17 Contract tests
| Id | Item | Service | Needs | Slice |
|---|---|---|---|---|
| W75 | Contracts: process to customer and iam | payment-process | W07, W11, W17, W18 | 1 |
| W76 | Contracts: process to payments, new operations | payment-process | W22, W43, W82 | 2 |
| W77 | Contracts: process to ledger, new operations | payment-process | W10, W32, W45 | 2 |
| W78a | **Superseded by ADR-0008 / D-076; replaced by: event contracts for `payment-hub.*.v1` events.** Was: Event contracts for rail events (accepted, rejected, received) | payment-hub-acl (was rail-fast) | W41b, W63 | 4 |
| W78b | Event contracts for order events and the capability event | payments | W43, W35b | 2 |
| W78c | Event contracts for core sync events | ledger | W47 | 2 |

### 11.18 Singapore production controls and scheduled payment (Slice 6)
| Id | Item | Service | Needs | Slice |
|---|---|---|---|---|
| W101a | Duplicate payment fingerprint check endpoint (same party, payee, currency, amount within configurable window) and customer confirmation flag | payments | W82 | 6 |
| W101b | Rule set `pay-duplicate-check` and duplicate-warning step in `pay-anti-scam-v1` | payment-process | W21, W101a | 6 |
| W102b | Fraud and mule-list adapter API `/fraud/v1` and mock server | libs/adapter-sdk | none | 6 |
| W102a | Enrich `pay-scam-signals` with velocity, rapid balance drain (over 80 percent), mule-list lookup via `FraudPort`, and `HOLD_FOR_CALLBACK` four-eyes review task in `pay-anti-scam-v1` | payment-process | W21, W102b | 6 |
| W103a | Money Lock tranche API (`POST /api/v1/accounts/{id}/money-locks` and four-eyes release) excluding locked funds from digital `availableBalance` | ledger | W10, W32 | 6 |
| W103b | Money Lock self-service lock endpoint and status in customer channel | customer-bff | W103a | 6 |
| W104 | Schema-governed AML transaction monitoring event feed `payments.aml-monitoring.v1` (MAS Notice 626) on every terminal and hold state change | payments | W03b | 6 |
| W105a | 24x7 scam and dispute report API (`POST /api/v1/disputes`) with optional immediate kill-switch trigger and 21-business-day SLA timer | customer | W19 | 6 |
| W105b | Dispute and scam report queue and investigation status in back office | backoffice-bff | W105a | 6 |
| W106a | **Dropped (D-080, D-081): stand-in is the bank's.** Was: 24x7 Stand-In mode during Core Close-of-Business (`policy: STAND_IN`, `standInLimit` reservation against sub-ledger shadow balance, and automatic catch-up core sync when COB ends) | ledger | W33, W47 | 6 |
| W106b | **Dropped (D-080, D-081).** Was: route `STAND_IN_HELD` in `pay-funds-reservation-v1` and `pay-posting-v1` to `pay-core-sync-v1` catch-up when core reopens | payment-process | W34, W49, W106a | 6 |
| W107a | **Superseded by ADR-0008 / D-076; replaced by: payment-hub-acl: `payment-hub.payment.returned.v1` event.** Was: Inbound `pacs.004` return message ingestion and `rail.credit-transfer.returned.v1` event | payment-hub-acl (was rail-fast) | W41b | 6 |
| W107b | Apply inbound `pacs.004` return (`COMPLETED` to `RETURNED`), trigger return-clearing posting (`L-2930` to `L-2020`) and customer notification | payments | W45, W107a | 6 |
| W108a | **Superseded by ADR-0008 / D-076; replaced by: payment-hub-acl: `:recall` request and `payment-hub.recall.answered.v1`.** Was: Outbound `camt.056` recall request and `camt.029` recall answer endpoint and events | payment-hub-acl (was rail-fast) | W41a | 6 |
| W108b | Four-eyes recall initiation from a completed order or dispute and handling of `camt.029` and `pacs.004` recall outcomes | payments | W107b, W108a | 6 |

> **Recall in M4 (ADR-0013, D-123).** Outbound recall is built as a service-owned case in `payments` (four-eyes approval, hub call outside the transaction, retry sweeper), not as a process family. The `recalls` feature switch is unchanged. W108b moves to the Process Engine on the conditions in ADR-0013 decision 8.
| W109 | Third reconciliation match: ingest `camt.053` settlement statement and reconcile against `A-1110` FAST settlement cycle totals | ledger | W68, W69 | 6 |
| W110 | Per-subprocess history level (`audit` vs `full` from profile) and daily PostgreSQL partition plus 30-day archive migration for instance and history tables | payment-process | W70 | 6 |
| W111a | Scheduled payment record (`SCHEDULED` status, execution date, cancel endpoint) and due-payment scheduler trigger | payments | W03b, W82 | 6 |
| W111b | Scheduled payment wait timer and execution-date re-run of eligibility, validation, controls and limits | payment-process | W06c, W111a | 6 |

**Count: 144 items** (124 items across slices 0–5, plus `W100` in slice 1 for plug-and-play stage toggles and `W101a`–`W111b` in slice 6 for Singapore production controls and scheduled payment).

**Critical path.** W01, W79, W06a, then W41a and W41b, W43, W44, then W06d (with W59 and W61a to W61b), W06e, W74b, W93b, then slice 6 (`W106a`–`W109`, `W111a`–`W111b`). Slices 1 and 2 run in parallel once slice 0 is merged, because they share only W01 and W82. The delivery lead sizes the days; this document gives the order and the dependencies only.

## 12. Open questions

| # | Question | Owner | Default until decided |
|---|---|---|---|
| Q1 | **Resolved (`D-074`, `W110`).** History level, daily partitions and retention for child instances (section 9) | Product owner | `audit` history level for straight-through children in bank profiles, daily PostgreSQL partitions, 30-day hot archive |
| Q2 | Raise engine gaps EG-1 to EG-7 on the engine project; which go into the engine's next release? | Engine maintainers | Workarounds of ADR-0007 |
| Q3 | FAST receiving-bank answer timeout and pacs.028 retry rules [VERIFY] | Banking domain | 20 s outbound timer, 3 enquiries at 30 s intervals [A] |
| Q4 | Does the cockpit search find children by the business-key prefix `paymentId/`? [VERIFY]; if not, a back-office trace page joins them | Process team | Back-office trace page `GET /v1/payments/{id}/trace` lists the children (W85, W86) |
| Q5 | NAPAS and VietQR scheme details for the worked example [VERIFY] | Banking domain | Example only; nothing is built for Vietnam in the MVP |
