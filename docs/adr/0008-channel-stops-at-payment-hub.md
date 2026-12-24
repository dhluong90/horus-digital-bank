# ADR-0008: The digital channel stops at the bank's payment hub

- Status: Accepted (product owner, 8 Dec 2026; D-076 to D-078; boundary services named ACLs by D-079; Q1 and Q3 decided by D-080 and D-081, 9 Dec 2026; payment flow style and `validUntil` by D-082 and D-083, 9 Dec 2026). Amends ADR-0004, ADR-0005 and ADR-0007; see "What this supersedes or amends".
- Date: 2026-12-08
- Deciders: product owner (decides), architecture (proposes), banking domain specialist (researches the open question)
- Scope: `process/payment-process`, `services/payments`, `services/ledger`, `adapters/*`, `libs/adapter-sdk`, `profiles/`
- Research input: banking domain note "Payment hub boundary" (8 Dec 2026), sections 1 to 5; vendor capability statements in it are assumptions until checked
- Detail: [overview](../architecture/overview.md) section 4, [service catalogue](../architecture/service-catalogue.md), [payment process design](../architecture/payment-process-design.md), [Singapore payments](../architecture/payments-singapore.md), [payment flow design](../architecture/payment-flow-design.md) (sync and event boundaries, event catalogue, timeouts; D-082, D-083)

## Context

ADR-0004, ADR-0005 and ADR-0007 gave HORUS Digital Bank its own way to the payment schemes: one rail adapter per scheme family (`rail-fast` first, then `rail-giro`, `rail-meps`, `rail-xb-<link>`), ISO 20022 mapping inside those adapters, a sub-ledger that posts rail clearing, settlement, suspense, fee and FX legs and syncs GL batches to the core, and a `reconciliation` service matching the sub-ledger to the core, the scheme cycle reports and the MAS `camt.053` statement. Slice 2 to Slice 6 of the MVP plan carry about 40 open issues for that work. `rail-fast` is designed but has no code; `ledger` is built for the POC.

A licensed bank already runs a payment hub (scheme connectivity, ISO 20022 messages, cut-offs, liquidity, settlement) and a core that posts the general ledger. A digital channel that also connects to FAST, posts clearing legs and reconciles settlement duplicates the bank's own hub, has to be certified per scheme, and cannot be sold to a bank that will not let a channel reach its scheme gateways. The architecture review of the ledger also found three blocking defects: a core call inside a database transaction, holds taken without row locks, and a four-eyes bypass on freeze. Fixing them only matters if the Ledger keeps its holds.

The product owner held a payment-domain brainstorm on 8 Dec 2026 and decided D-076 to D-078.

## Decision

HORUS Digital Bank is a digital channel: it owns payment initiation, the customer's Payment Order and customer-side controls, and it hands every outbound payment to the bank's payment hub through one anti-corruption layer (ACL), the `payment-hub-acl` service; scheme connectivity, ISO 20022 messaging, cut-offs, settlement, GL posting and reconciliation stay with the bank's hub and core.

What this means in practice:

1. **One ACL, not one adapter per rail.** `rail-fast` is dropped. A single deployable `payment-hub-acl` speaks the HORUS hub API `/hub/v1` on its inside and has pluggable backends on its outside, like `core-acl` does for `/core/v1` (D-079): `simulated` first, then one backend per real hub (for example `aci`) when a bank arrives, selected per bank profile. A remittance partner can be another backend behind the same API for a bank with no correspondent network (D-078). See "ACL contract and capability matrix" below.
2. **The digital bank keeps:**
   - **Initiation contexts:** payees (`customer`), standing instructions and scheduled payments, billers, QR decode (`payments`).
   - **The Payment Order as the customer sees it:** intent, lifecycle, history and events, in `payments`, orchestrated by `payment-process` (BPMN plus Rule Engine). A payment type is a configuration profile, not code.
   - **Customer-side controls:** limits and counters, passkey step-up, cooling-off, Money Lock, payee name check, scam warnings, duplicate warning, kill switch (MAS E-Payments User Protection Guidelines and the Shared Responsibility Framework).
   - **Status matching with the hub:** stuck orders, late outcomes and returns are matched against hub status and turned into order transitions and customer notifications. This is lighter than reconciliation: no clearing accounts, no statements, no GL.
3. **The digital bank no longer owns:** scheme messages (`pacs.008`, `pacs.002`, `pacs.028`, `pacs.004`, `camt.056`, `camt.029`, `camt.053`), rail selection by scheme, settlement cycles, clearing and settlement postings, GL batches, inbound credit posting and unapplied-credit returns. The digital bank receives the results as hub events.
4. **Card issuing and authorisation are out.** Card management journeys (freeze, limits, PIN, replace) go through the processor's API (capability 07) behind its own ACL.
5. **Payment Hub accelerator, later.** Rails, settlement and a ledger become a separate HORUS "Payment Hub" accelerator for banks without a hub. It is built only when a bank needs it, and it implements the same `/hub/v1` API, so the digital bank does not change.
6. **Ledger dropped (D-077, decided by D-080).** The double-entry sub-ledger leaves the digital bank; `payments` keeps a thin register (hold references, the idempotency keys we sent, limit counters, Money Lock requests with their lien references), with no balances and no postings. The hub checks funds by default (pattern A); a channel hold through `core-acl` is an optional tenant setting for orders that wait (pattern B). The three blocking ledger defects close as obsolete. The Ledger design is parked, not deleted, for a later "fintech on a partner bank" model (model F) and for the Payment Hub accelerator.
7. **Account-level controls live in the core.** Money Lock is a core lien with a release restriction, and the kill switch is applied as an account-level digital debit block in the core or hub, because the hub, GIRO, cards and branch spend the same balance. The digital bank owns the customer journey (lock, unlock request with delay or four-eyes, kill switch trigger) and keeps the lien reference. Stand-in during core close-of-business is the bank's credit risk and belongs to the core or the hub; the digital bank only reads availability and either submits or tells the customer the payment is queued.
8. **Overseas payments (D-078):** two journeys over one Payment Order model, both executed by the hub. PayNow cross-border links (UPI India, DuitNow Malaysia, PromptPay Thailand), instant, with a per-customer corridor cap that defaults to S$1,000 a day in the profile [VERIFY per corridor]. SWIFT remittance through the bank's correspondent network. For both, the digital bank supplies a firm FX quote id taken before the customer confirms (re-quoted on expiry), the send or receive amount, the purpose code, full originator data from KYC (never typed by the customer), and the beneficiary in the shape the corridor needs: a foreign proxy with a name lookup for the links; name, structured address, account or IBAN, BIC or local clearing code and charge bearer for SWIFT. The hub prices, screens, routes, generates or accepts the UETR, settles and tracks (gpi); the digital bank shows customer-friendly states. Where the hub assigns its own UETR, the ACL records it against `paymentId` so gpi tracking and status matching still key correctly. There is no silent fallback between the two journeys: a switch from a PayNow link to SWIFT (or back) changes fee, FX, delivery time and charge bearer, so it is a new quote and a new confirmation by the customer, before step-up.
9. **Flow style (D-082).** Synchronous, keyed calls up to the hub's acknowledgement; events from the hub and from `payments` outward, keyed `tenantId:paymentId`. A payment is submitted to the hub once, ever: a hub reject is final for that order, and the customer makes a new order with fresh consent and step-up (clarification of D-082, 9 Dec 2026). Every submission carries `validUntil` (D-083), a receipt deadline, not an execution deadline. "Not found" is final only when the backend declares that its hub honours `validUntil` and the deadline plus a clock-skew grace has passed; otherwise an unresolved order goes to the four-eyes repair queue. Detail: [payment flow design](../architecture/payment-flow-design.md).

### Context map

Upstream (U) and downstream (D) follow DDD context-map notation. ACL: anti-corruption layer. OHS/PL: open host service with a published language.

```mermaid
flowchart LR
  subgraph Channel ["HORUS Digital Bank (digital channel)"]
    INI["Initiation<br/>payees, scheduled and standing,<br/>billers, QR"]
    PO["Payment Order<br/>payments + payment-process<br/>lifecycle, history, events"]
    CTL["Customer controls<br/>limits, step-up, cooling-off,<br/>Money Lock, name check, scam"]
    SM["Status matching<br/>stuck, late, returned"]
    HACL["payment-hub-acl<br/>/hub/v1; backends: simulated, aci, ..."]
    CACL["core-acl<br/>/core/v1; backends: simulated, t24, finacle, ..."]
    KACL["card processor ACL<br/>capability 07"]
    LED["thin register in payments<br/>hold refs, keys, limit counters<br/>(D-080; ledger dropped)"]
  end
  subgraph Bank ["Bank systems (external)"]
    HUB["Bank payment hub<br/>FAST, PayNow, GIRO, MEPS+,<br/>SWIFT, PayNow links, settlement"]
    CORE["Bank core<br/>accounts, earmarks, GL"]
    CARD["Card processor"]
  end
  subgraph Later ["Later, only when a bank needs it"]
    PHA["HORUS Payment Hub accelerator<br/>rails, settlement, ledger<br/>implements /hub/v1"]
    REM["Remittance partner"]
  end
  INI -- "1. customer intent" --> PO
  CTL -- "2. decisions (Rule Engine)" --> PO
  PO -- "3. submit order, status query,<br/>recall request, quote" --> HACL
  HACL -- "4. D: conforms via ACL<br/>U: hub API (OHS/PL)" --> HUB
  HUB -. "5. status, returns, credit advices" .-> HACL
  HACL -. "6. hub events" .-> SM
  SM -- "7. order transitions" --> PO
  PO -- "8. limit counters, optional hold (pattern B)" --> LED
  LED -- "9. place, query, release hold" --> CACL
  CACL -- "10. D via ACL" --> CORE
  KACL -- "11. D via ACL" --> CARD
  PHA -. "12. alternative upstream, same /hub/v1" .-> HACL
  REM -. "13. another backend of the same ACL" .-> HACL

  classDef host fill:#E8F4EC,stroke:#1B5E3A,color:#16231F,stroke-width:2px
  classDef acl fill:#FFFFFF,stroke:#1B5E3A,color:#16231F,stroke-width:2px
  classDef ext fill:#FFFFFF,stroke:#7A8A80,color:#16231F
  classDef paused fill:#FFF8EC,stroke:#A66300,color:#16231F,stroke-dasharray:3 3
  classDef later fill:#FBFDFB,stroke:#7A9A86,color:#16231F,stroke-dasharray:6 4
  class INI,PO,CTL,SM host
  class HACL,CACL,KACL acl
  class HUB,CORE,CARD ext
  class LED paused
  class PHA,REM later
  style Channel fill:none,stroke:#1976D2,stroke-width:2px,stroke-dasharray:5 5
  style Bank fill:none,stroke:#999,stroke-width:2px,stroke-dasharray:5 5
  style Later fill:none,stroke:#7A9A86,stroke-width:2px,stroke-dasharray:5 5
```

### Payment Order lifecycle (agreed shape)

The customer-facing lifecycle is `INITIATED → VALIDATED → AUTHORISED → ROUTED → SENT → SETTLED | FAILED | RETURNED`. `ROUTED` means the hub accepted the order (`pain.002` `ACCP`; a technical `ACTC` only records the hub reference); `SENT` means the hub reports it in settlement (`ACSP`); `SETTLED` is `ACSC`; `FAILED` is `RJCT` with the hub's reason code (for example `AC04`, `AM04`); `RETURNED` comes from a return or accepted recall event (`pacs.004` seen as a hub event or `camt.054`). These states come only from the hub. The hub may also report `PDNG` (pending, for example stand-in or store-and-forward during core end of day, D-081). `PDNG` proves the hub has the order, so it is `ROUTED` with a pending flag (`hubPending`), not a new state: the customer-facing meaning ("your bank has it") and every exit are the same as `ROUTED`, so a flag keeps the lifecycle and its consumers unchanged. From `AUTHORISED` or `UNKNOWN`, `PDNG` moves the order to `ROUTED` and sets the flag; from `ROUTED` it sets the flag. `payment-hub-acl` publishes `payment-hub.payment.pending.v1`, and `payments` emits `payments.order.hub-pending.v1`, so the app can say "queued by your bank". While the flag is set, the process pauses the service level's status timer and resolution deadline and arms the stand-in deadline instead (profile `hubPendingDeadline`, default end of the bank's close-of-business window plus 30 minutes). A later `ACCP` clears the flag (`payments.order.hub-resumed.v1`) and re-arms the status timer; a later `ACSP`, `ACSC` or `RJCT` moves the order as from `ROUTED`. Status ranking: `ACTC` < `ACCP` = `PDNG` < `ACSP` < `ACSC`; `RJCT` is final before settlement. The side states of the current 13-state model stay (`PENDING_REVIEW`, `BLOCKED`, `PENDING_AUTH`, `EXPIRED`, `SCHEDULED`, `REJECTED`, `UNKNOWN`). Mapping from the current names: `RESERVED` becomes `AUTHORISED`, `COMPLETED` becomes `SETTLED`. The rename in code and events is a follow-up issue; events stay additive (D-054, D-055).

| From | Trigger | To | Event `payments.order.*.v1` |
|---|---|---|---|
| none | order created | `INITIATED` | `initiated` |
| `INITIATED` | eligibility and account validation pass | `VALIDATED` | `validated` |
| `INITIATED`, `VALIDATED` | a check refuses | `REJECTED` | `rejected` |
| `VALIDATED` | controls, limits, screening and step-up pass; optional channel hold placed (pattern B, D-080) | `AUTHORISED` | `authorised` |
| `AUTHORISED` | hub accepts the order (`ACCP`) | `ROUTED` | `routed` |
| `AUTHORISED` | hub reports pending (`PDNG`), by acknowledgement, event or query | `ROUTED`, `hubPending` set | `routed`, `hub-pending` |
| `AUTHORISED` | hub refuses at submission | `FAILED` | `failed` |
| `AUTHORISED` | submit timed out with no acknowledgement and the status queries found nothing (D-082) | `UNKNOWN` | `status-unknown` |
| `ROUTED` | hub reports pending (`PDNG`) | `ROUTED`, `hubPending` set | `hub-pending` |
| `ROUTED` with `hubPending` | hub releases the order (`ACCP`) | `ROUTED`, `hubPending` cleared | `hub-resumed` |
| `ROUTED` | hub reports sent to the scheme or correspondent (`ACSP`) | `SENT` | `sent` |
| `ROUTED`, `SENT` | hub reports settled | `SETTLED` | `settled` |
| `ROUTED`, `SENT` | hub reports rejected; optional hold and limit counter released by compensation | `FAILED` | `failed` |
| `ROUTED`, `SENT` | no hub answer within the status timeout (not while `hubPending`: a pending order that outlives the stand-in deadline stays `ROUTED` and a repair case `ESCALATED` opens) | `UNKNOWN` | `status-unknown` |
| `UNKNOWN` | hub says accepted (`ACCP`) or pending (`PDNG`) | `ROUTED` (`hubPending` set on `PDNG`) | `routed` (and `hub-pending`) |
| `UNKNOWN` | hub says in settlement (`ACSP`) | `SENT` | `sent` |
| `UNKNOWN` | status matching: hub says settled, or rejected, or not found after `validUntil` plus the clock-skew grace where the backend declares "honours `validUntil`" (D-083, reason `NOT_RECEIVED_BY_HUB`) | `SETTLED`, `FAILED` | `settled`, `failed` |
| `UNKNOWN` | resolution deadline passes; or "not found" from a backend that does not honour `validUntil` (never final) | `UNKNOWN`, four-eyes repair item | none (repair item) |
| `SETTLED` | hub reports a return or an accepted recall | `RETURNED` | `returned` |

```mermaid
stateDiagram-v2
  [*] --> INITIATED
  INITIATED --> VALIDATED: checks pass
  INITIATED --> REJECTED: check refuses
  VALIDATED --> REJECTED: control or limit refuses
  VALIDATED --> AUTHORISED: signed, optional hold placed
  AUTHORISED --> ROUTED: hub accepted or pending
  AUTHORISED --> FAILED: hub refused
  AUTHORISED --> UNKNOWN: submit timed out
  ROUTED --> ROUTED: PDNG sets hubPending, ACCP clears it
  ROUTED --> SENT: hub sent to scheme
  ROUTED --> SETTLED: hub settled
  SENT --> SETTLED: hub settled
  ROUTED --> FAILED: hub rejected
  SENT --> FAILED: hub rejected
  ROUTED --> UNKNOWN: no answer by the status timer
  SENT --> UNKNOWN: no answer
  UNKNOWN --> ROUTED: hub accepted or pending
  UNKNOWN --> SENT: hub in settlement
  UNKNOWN --> SETTLED: matched settled
  UNKNOWN --> FAILED: rejected, or not found after validUntil where honoured
  SETTLED --> RETURNED: return or recall
  REJECTED --> [*]
  FAILED --> [*]
  SETTLED --> [*]
  RETURNED --> [*]
```

### Hand-off to the hub

Submission is an async wait state: no thread, connection or row lock is held while the hub works (T-07). A timeout leads to a status query, never a resend; the idempotency key is the `paymentId` and the `uetr` is carried unchanged.

```mermaid
sequenceDiagram
  autonumber
  participant PP as payment-process
  participant PAY as payments
  participant HA as payment-hub-acl
  participant HUB as Bank payment hub
  rect rgba(232, 244, 236, 0.6)
    Note over PP: TX A: claim step, arm status timer (profile hubStatusTimeout)
  end
  PP->>PAY: submit-to-hub, key paymentId:pay-hub-submit-v1:submit:1
  rect rgba(232, 244, 236, 0.6)
    Note over PAY: TX B: order AUTHORISED, execution row, outbox
  end
  PAY->>HA: POST /hub/v1/payment-orders, outside any TX, Idempotency-Key paymentId, uetr, validUntil
  HA->>HUB: hub-native order (mapping inside the ACL backend only)
  HUB-->>HA: accepted (ACCP)
  HA-->>PAY: 202 ROUTED
  rect rgba(232, 244, 236, 0.6)
    Note over PAY: TX C: order ROUTED, outbox payments.order.routed.v1
  end
  alt hub settles
    HUB--)HA: status SETTLED
    HA--)PAY: payment-hub.payment.settled.v1
    Note over PAY: TX D: order SETTLED, outbox, notify
    PAY--)PP: payments.order.settled.v1 correlates the wait state
  else hub rejects
    HUB--)HA: status REJECTED with reason
    HA--)PAY: payment-hub.payment.rejected.v1
    PAY--)PP: payments.order.failed.v1, then pay-compensation-v1 releases the optional hold and the limit counter
  else status timer fires
    PP->>PAY: status query, key paymentId:pay-hub-submit-v1:status:n
    PAY->>HA: GET /hub/v1/payment-orders/{endToEndId}, never a resubmit
    Note over PP: still no answer after the profile's retries: UNKNOWN, hold and counter kept; not found after validUntil is FAILED only where the hub honours validUntil, else repair (D-083)
  end
```

### Hub API (`/hub/v1`) in outline

The contract lives in `libs/adapter-sdk/api/payment-hub-acl.yaml` (replacing `rail-adapter.yaml`) and is written in a follow-up issue. Submit is "accept and acknowledge" (D-082): `202` with the hub reference within the 5 s timeout, `422` with a canonical reason, or `504 HUB_TIMEOUT` meaning "outcome not known"; each submission carries `validUntil` (D-083). Each backend of `payment-hub-acl` maps it to the bank's hub, whether the hub speaks ISO 20022 `pain.001`/`pain.002` or its own REST. Each capability is declared by flag per backend (see the capability matrix below). Rows 1 to 3 and 6 to 8 are the MVP minimum; 4, 5, 9 and 10 are needed before a bank's operations team signs off production.

| # | Capability | Operation | Digital bank owns | Hub or core owns |
|---|---|---|---|---|
| 1 | Submit | `POST /hub/v1/payment-orders` | Canonical `PaymentInstruction` (pain.001 semantics, `validUntil` (D-083), `Money` in minor units, end-to-end id, `uetr` if the hub accepts ours, service level such as `INSTANT`, `GIRO`, `HIGH_VALUE`, `XB_PAYNOW`, `SWIFT`, requested execution date, FX quote id, `holdReference` of the channel hold in pattern B), `Idempotency-Key` = `paymentId`, step-up evidence and channel risk context. Submitted once, ever: a reject is final | Scheme and account validation, funds control (consuming our `holdReference` where it can), sanctions screening, routing, debit, scheme message |
| 2 | Acknowledgement | `202` with hub reference (or `ACTC`/`RJCT`) | Store the hub reference, show "processing" | Technical validation |
| 3 | Status | Hub event (`pain.002` statuses by webhook or queue); `GET /hub/v1/payment-orders/{endToEndId}` as fallback | Map to order states; notify; **query after a timeout, never resubmit** | Status of record and reason codes |
| 4 | Cancel before execution | `POST /hub/v1/payment-orders/{endToEndId}:cancel` (`camt.055` or proprietary) | Cancel window, customer confirmation; local cancel while scheduled or awaiting approval | Whether cancel is still possible |
| 5 | Recall request | `POST /hub/v1/payment-orders/{endToEndId}:recall` (proprietary or `camt.055`) | Intake, reason, customer declaration, case reference, status shown | `camt.056` to the scheme, `camt.029` answer, follow-up, return posting |
| 6 | Returns | Hub event with the original end-to-end id, reason and the returned amount, which may be less than the original (charges, FX) (`pacs.004` received, or `camt.054`) | Order to `RETURNED` with the returned amount, notify, restore limit usage if the tenant policy says so | Receipt, crediting the customer, return fees |
| 7 | Proxy lookup | `POST /hub/v1/proxy-lookups` (PayNow and cross-border links) | Rate limit per customer against enumeration, show the masked name, **do not cache the name beyond the order** (PDPA) | Scheme participant connection to the addressing service |
| 8 | Payee name check | Same-bank: core account inquiry; PayNow: from the proxy lookup; FAST to account number: none known [VERIFY] | Show the name before confirmation and record that the customer saw it | Name source |
| 9 | Credit and debit advices | Hub or core event, `camt.054` | Real-time alerts | Posting of record |
| 10 | Status matching | `GET /hub/v1/payment-orders?businessDate=` extract | Every order has exactly one final hub status by T+1, zero tolerance; breaks to operations | Answering the extract; its own reconciliation |
| - | FX quote | `POST /hub/v1/fx-quotes` | Show rate, fee and destination amount; lock and expiry handling | Rate and margin (treasury) |
| - | Availability | `GET /hub/v1/availability` | Show "queued" or refuse per tenant policy | Cut-offs per service level, stand-in |

ACL events, published on `payment-hub-acl.events.v1`, keyed `tenantId:paymentId` and consumed by `payments` only: `payment-hub.payment.{acknowledged,accepted,pending,sent,settled,rejected,returned}.v1`, `payment-hub.recall.answered.v1`, `payment-hub.credit.received.v1` (keyed `tenantId:accountId`). `pending` (`PDNG`) is added by D-082. The full catalogue is in the [payment flow design](../architecture/payment-flow-design.md) section 5.

### ACL contract and capability matrix (D-079)

The boundary to each bank system is one anti-corruption layer service: `payment-hub-acl` for the hub and `core-acl` for the core. Each speaks the HORUS contract on its inside (`/hub/v1`, `/core/v1`) and has pluggable backends on its outside, selected per bank profile (`acl.paymentHub.backend`, `acl.core.backend`):

- `simulated`: the stateful test bank used for development, tests and demos. It accepts, rejects with reason codes, times out, accepts late, returns, answers recalls, opens a close-of-business window, runs a non-idempotent "old core" mode, and injects faults through its control API. The simulator is a backend of the ACL, not a separate service.
- One backend per real system, added when a bank brings it (for example `t24`, `finacle` for `core-acl`; `aci` for `payment-hub-acl`). Vendor mapping lives only inside its backend.

The contract is designed from the digital bank's needs (the operations in the hub API table above and the `CorePort` capabilities), not copied from a vendor API. Each backend declares a capability matrix. The ACL reads it and either compensates or the bank profile switches the dependent feature off through its stage toggle (D-073); the process and `payments` never branch on the vendor.

| Capability | When the backend lacks it, the ACL... | Feature toggled off when it cannot compensate |
|---|---|---|
| Status push (webhook or queue) | Polls `GET` status on the profile's interval until a final status | None |
| Native idempotency (key or dedup on our end-to-end id) | Registers our unique reference before the call and never resends: a timed-out submission is resolved by status query only. Only a backend that declares this capability may be resent to by the ACL, and never after `validUntil` | If no status query either: submission goes to the four-eyes repair queue after a timeout |
| Holds or earmark API | Lets the hub do the funds check (pattern A) | Channel hold for approval-pending and future-dated orders (pattern B) |
| Hub consumes a channel hold (`holdReference` on the submission) | `payments` releases the channel hold once the hub accepts the order (`ACCP`, or `ACSP` and later if `ACCP` is skipped), so the customer is not earmarked twice | Pattern B for that hub, if the hub's funds check counts our hold against the same order [VERIFY per bank] |
| Money Lock lien with a release restriction | None; a lien cannot be emulated in the channel | Money Lock (DBK-F-050) |
| Reason codes | Maps vendor codes to the canonical ISO 20022 reasons (`AC04`, `AM04`, ...) in a backend table; unknown codes map to a generic failure and are logged. Sanctions, regulatory and fraud codes (`RR04`, sanctions holds, `FRAD`) always map to the generic customer text `PAYMENT_BLOCKED`, never to a text that tips off | None |
| Honours `validUntil` (D-083) as a receipt deadline | Never sends a submission (first send or resend) after `validUntil`. It never answers "not found" as final: a submission sent before `validUntil` can still reach the hub later (an HTTP call that timed out after receipt, an inbound queue, store-and-forward during core end of day) | Final "not found": every unresolved order goes to the four-eyes repair queue instead of `FAILED` |
| Pending status (`PDNG`) | Without `PDNG` the order stays `ROUTED` (or `UNKNOWN`) until the next status; availability comes from the bank's published windows | None |
| Runs through close of business | Answers `availability` as closed during the window; the tenant policy `REJECT` or `QUEUE` applies (Q3) | Instant payments during the window, if the policy is `REJECT` |

All vendor rows are assumptions [A] from the banking domain note "Payment hub boundary" (8 Dec 2026), not checked against vendor manuals; each is verified with the bank that brings the backend.

| Backend | Status push | Idempotency | Holds or earmark | Money Lock lien | Reason codes | Close of business |
|---|---|---|---|---|---|---|
| `simulated` | Yes, or poll-only mode | Yes, or "old core" mode without | Yes | Yes | ISO 20022 | Configurable window |
| `t24` (Temenos Transact) [A] | Not in the note; assume poll | No native key on older OFS paths: register and query | Locked amount | To confirm per bank | Mapped | Partial; postings often restricted during COB |
| `finacle` (Infosys Finacle) [A] | Not in the note; assume poll | Unique request id; dedup depends on bank configuration | Lien with reason code and expiry | Lien type, to confirm | Mapped | Usually posts during EOD |
| `flexcube` (Oracle FLEXCUBE) [A] | Not in the note; assume poll | External reference duplicate check | Amount block | To confirm | Mapped | May restrict online posting during EOD |
| `vault` (Thought Machine) [A] | Streaming | Native client request id | Outbound authorisation | To confirm | Mapped | No batch COB |
| `mambu` [A] | Not in the note; assume poll | `Idempotency-Key` header | Authorisation hold | To confirm | Mapped | No COB window |
| `aci` and other hubs (Temenos Payments Hub, Finastra GPP, Volante) [A] | `pain.002` by webhook or queue | Dedup on instruction or end-to-end id | Hub funds control only; no standalone hold | Not a hub capability; core lien | ISO 20022 `pain.002` | Stand-in or store-and-forward |

## Options considered

1. **The channel stops at the hub; one hub ACL with pluggable backends (chosen).**
   - Pros: matches how a licensed bank is organised; no scheme certification for HORUS; one ACL and one contract test kit instead of one adapter per scheme; settlement, GL and reconciliation stay with the systems of record; the product sells to banks that keep their hub. About 40 open MVP issues for rails, posting and reconciliation drop or shrink.
   - Cons: the demo depends on the `simulated` hub backend rather than a FAST simulator; hub APIs differ per vendor, so each hub family needs its own backend in the ACL; a bank without a hub needs the later Payment Hub accelerator.
   - Cost: one ACL deployable and contract, a `simulated` hub backend, and reworked route/execute and posting stages.
2. **Keep per-rail adapters and the sub-ledger (ADR-0004, ADR-0007 as written).**
   - Pros: a full end-to-end story without any bank system; already designed.
   - Cons: duplicates the bank's hub and GL; scheme certification and a settlement ledger per market; most banks would not let a channel reach the schemes; the ledger defects must be fixed now.
   - Cost: the largest remaining part of the MVP plan.
3. **Call the core for everything, no hub.**
   - Pros: one external system.
   - Cons: few cores carry scheme connectivity; it couples the channel to the core's batch windows and puts payments back on the core's close-of-business limits.
4. **Build the HORUS Payment Hub accelerator now, inside this repository.**
   - Pros: serves banks without a hub from day one.
   - Cons: a second product inside the channel; no bank has asked for it; it repeats option 2 under another name.

## What this supersedes or amends

| Document | Change |
|---|---|
| ADR-0004 (sub-ledger and core adapter) | **Amended; the sub-ledger is dropped from the digital bank by D-080.** Rail clearing, settlement, suspense, fee and FX legs, GL micro-batches (D-038) and the three reconciliation matches leave the digital bank. Q1 is decided (D-080): the core's hold API, through `core-acl`, replaces our own holds; `payments` keeps a thin register; the Ledger design is parked for model F. The `CorePort` becomes the `core-acl` contract (`/core/v1`: account read, holds place, query by reference, release) |
| ADR-0005 (service catalogue) | **Amended.** `rail-fast` is replaced by `payment-hub-acl` in the MVP list (still 10 services). Later list: `rail-giro`, `rail-meps` and `reconciliation` are dropped (they belong to the Payment Hub accelerator); the first real backend of `payment-hub-acl` (for example `aci`) is added. `ledger` is marked paused, under review |
| ADR-0007 (reusable subprocesses, plug-in rails, profiles) | **Amended.** Rails are no longer plug-ins of the digital bank. `pay-route-and-execute-v1` and `pay-rail-fast-v1` give way to one hub submission stage (working name `pay-hub-submit-v1`) with the wait pattern above; the generated dispatcher is needed only if a tenant has more than one execution target. `pay-rail-onus-v1` stays until Q2. `pay-posting-v1` and `pay-core-sync-v1` are under review with the Ledger (Q1). The parent `payment-inbound-credit` shrinks to an alert on `payment-hub.credit.received.v1`; `payment-inbound-return` becomes applying a hub return event. The rail capability registry becomes a service-level capability record per tenant. Mandatory stages (D-073): the earmark stage and the hub submission stage; posting is no longer mandatory |
| ADR-0003 (configurable process) | Unchanged in principle. "A different market's rails need new rail adapters" now reads: a different hub needs a new backend in `payment-hub-acl`; a different market needs new rule rows and service levels |
| ADR-0006 (contracts) | `rail-adapter.yaml` becomes `payment-hub-acl.yaml`; the existing `core-adapter.yaml` is renamed `core-acl.yaml` with the next code change |

Decisions superseded or amended are listed in [decisions](../decisions.md) under D-076 to D-078.

## Consequences

- **Easier**
  - Each payment makes one hub submission and at most a few status queries, against today's core hold, rail send, status enquiries, core post and GL batch. At 100 payments a second (overview section 8) that is about 100 hub calls a second plus the earmark, instead of about 200 core calls plus rail traffic.
  - A new scheme or corridor at the bank needs a service-level code and rule rows, not a new HORUS ACL backend.
  - The digital bank holds no settlement or GL money; no suspense accounts to age, no statements to ingest.
- **Harder**
  - Hub APIs are not standard. The first real backend is sized only when a bank's hub is known (D-009, D-013). The `simulated` backend must model accept, sent, settle, reject with reason codes, timeout, late accept, return and recall so the demo stays credible.
  - The customer-facing state now depends on hub event quality. Status matching must cope with missing, late and duplicated hub events (idempotent consumers keyed on `paymentId` and hub status sequence).
  - A channel hold (pattern B) sits between two systems: the register in `payments` keeps the reference and key, the core keeps the hold, and an expiry sweep releases holds of terminal orders (D-080). A kill switch that only blocks the app would miss scheduled orders already at the hub, so the account-level block must be agreed with each bank.
- **Obligations**
  - Architecture writes `payment-hub-acl.yaml`, the `simulated` hub backend profile and the reworked stage contracts in the payment process design, and updates the bank profile schema (service levels instead of rails).
  - The delivery lead re-plans the affected issues (pull request list); the product manager re-estimates the roadmap.
  - The product owner decides Q1; the banking domain specialist takes Q2 and Q4 to the first bank workshop and verifies the [A] and [VERIFY] items.
  - Code renames (`RESERVED` to `AUTHORISED`, `COMPLETED` to `SETTLED`) ship additively with the next `payments` change.

## Open questions

- **Q1. Core earmark instead of our own hold (D-077). Decided by D-080 (9 Dec 2026): the proposed resolution below is accepted.** The research found that every likely core exposes an account-level earmark by API: Temenos Transact locked amount, Infosys Finacle lien, Oracle FLEXCUBE amount block, Thought Machine Vault outbound authorisation, Mambu authorisation hold [A: vendor capability, not checked against manuals]. Idempotency is native on Vault, Mambu and the hubs; on older cores the caller must send a unique reference and query before retry [A]. Proposed:
  - **Drop the double-entry sub-ledger** from the digital bank. No balances of record, no postings, no shadow available balance; the app shows the core's available balance (last value with a timestamp when the core is unreachable).
  - **Keep a thin register inside `payments`:** hold references returned by the core or hub with amount, account, expiry, state and the idempotency key we sent; limit usage entries per customer, limit type and business day; Money Lock requests with the core lien reference. Its jobs are idempotency (query before retry), expiry sweeps for holds we placed, and audit. A hold state changes by hand only under maker-checker.
  - **Funds check by the hub by default (pattern A).** A channel-placed core hold (pattern B) is an optional tenant setting, used only for orders that wait: approval pending or future-dated. Placing our own hold in pattern A would earmark the customer twice.
  - If accepted, `services/ledger` is retired from the digital bank, `core-acl` serves earmarks directly, the earmark stage calls `payments`, and the three blocking ledger defects close as obsolete. If rejected, the Ledger stays as a hold mirror only and the three defects are fixed before any production use.
  - Pending this decision, D-071 (Money Lock, stand-in) and DBK-F-050, DBK-F-051 are marked "amended, pending": Money Lock becomes a core lien journey, and stand-in becomes "the channel behaves correctly when the bank is in stand-in".
- **Q2. On-us transfers.** Does the hub execute book transfers inside the bank, or does `core-acl` post them? Until answered, the POC path (`ledger` to the mock core, today's stand-in for `core-acl` with the `simulated` backend) stays as it is.
  - Note (#591, #602): the demo stack's `simulated` hub books both legs of an on-us transfer (account or PayNow proxy registered at this bank) on the simulated core so the demo books balance. That is simulator behaviour only and is not the answer to Q2.
- **Q3. Cut-off and close-of-business. Decided by D-081 (9 Dec 2026): Stand-In belongs to the bank's hub or core; supersedes D-061.** With the hub owning cut-offs, is D-061 (reject during core close-of-business) replaced by the hub's availability answer per service level? Proposed: yes, with the tenant policy `REJECT` or `QUEUE` kept in the profile.
- **Q4. Questions for the first bank** (from the research): which hub and core it runs, and whether its hub does funds control (pattern A) or expects a channel hold (pattern B); whether the hub dedups on our end-to-end id or idempotency key (if not, the timeout rule needs a manual check step); whether Money Lock already exists as a core lien type (DBK-F-050 depends on it); who sends customer notifications for hub events; who provides FX quotes and with what validity; who connects to the PayNow addressing service and the cross-border links; whether the channel can request the account-level digital debit block for the kill switch.
