# Payment flow design: request-response or event-driven?

_Author: program architect. Date: 9 Dec 2026. Status: accepted by the product owner, 9 Dec 2026: section 8 decided as [D-082](../decisions.md) (the hybrid line), [D-080](../decisions.md) confirmed as pattern A by default, and [D-083](../decisions.md) (`validUntil`). Builds on [ADR-0008](../adr/0008-channel-stops-at-payment-hub.md), D-076 to D-081. Nothing here is built yet; the ACL contracts follow from section 7. Revised 9 Dec 2026 after the banking review of PR #267 (consistency fixes, no new decision): "not found" is final only where the hub honours `validUntil` (D-083), one submission per payment ever (clarification of D-082), and `PDNG` as `ROUTED` with `hubPending` (section 4.5)._

## 1. Recommendation

**Use a hybrid: an orchestrated core with event-driven edges.** Calls that need an answer before the next step are synchronous and short: app to BFF, BFF to `payment-process`, `payment-process` to `payments`, `iam` and `customer`, and `payments` to the two ACLs (submit, status query, holds, proxy lookup). Everything that happens later or happens to many listeners is an event: the hub's statuses come back as events (hub to ACL to Kafka), `payments` publishes every order change, and the BPMN process waits on those events, the BFF pushes them to the app, notifications react to them.
**Why:** the hub decides the outcome in seconds (PayNow) to days (SWIFT), so nothing may wait on it with a thread open; but the steps before submission need a yes or no at once, and sending them as events would add latency and a second correlation problem with no gain.
**Honest note:** events do not give exactly-once money movement. The idempotency key (`paymentId`) on the hub submission and the rule "query, never resubmit" do. Events give us safe waiting, loose coupling and an audit trail.
Pure choreography is rejected for the money path. It is allowed only for side effects with no money and no compensation (alerts, projections, AML feed).

### Where the line falls

Solid arrows are synchronous calls with a timeout. Dotted arrows are Kafka events through an outbox.

```mermaid
flowchart LR
  subgraph Public_Zone ["Public Zone"]
    APP["Customer app (PWA)"]
  end
  subgraph DMZ_Zone ["Banking DMZ"]
    EDGE["edge-gateway"]
  end
  subgraph Internal_Zone ["Internal Trusted Zone (HORUS Digital Bank)"]
    BFF["payments-bff"]
    PP["payment-process<br/>BPMN + Rule Engine"]
    PAY["payments<br/>Payment Order + thin register"]
    IAM["iam / customer"]
    HA["payment-hub-acl"]
    CA["core-acl"]
    K[("Kafka<br/>topic per service")]
  end
  subgraph Bank_Zone ["Bank systems"]
    HUB["Bank payment hub"]
    CORE["Bank core"]
  end
  APP -- "1. HTTPS, 202 at once" --> EDGE
  EDGE -- "2. route" --> BFF
  BFF -- "3. command, 202 when durable" --> PP
  PP -- "4. keyed commands, sync" --> PAY
  PP -- "5. step-up, payee, sync" --> IAM
  PAY -- "6. submit, query, proxy lookup, sync" --> HA
  PAY -- "7. place, query, release hold, sync" --> CA
  HA -- "8. hub API" --> HUB
  CA -- "9. core API" --> CORE
  HUB -. "10. webhook or queue: pain.002, returns" .-> HA
  HA -. "11. payment-hub events" .-> K
  K -. "12. hub events, consumer: payments only" .-> PAY
  PAY -. "13. order events" .-> K
  K -. "14. order events wake BPMN wait states" .-> PP
  K -. "15. order events, push to the app" .-> BFF

  classDef client fill:#E3F2FD,stroke:#1565C0,color:#16231F
  classDef host fill:#E8F5E9,stroke:#2E7D32,color:#16231F
  classDef engine fill:#E0F2F1,stroke:#00796B,stroke-width:2px,color:#16231F
  classDef db fill:#FFF8E1,stroke:#F9A825,color:#16231F
  classDef external fill:#F3E5F5,stroke:#6A1B9A,color:#16231F
  class APP,EDGE client
  class BFF,PAY,IAM,HA,CA host
  class PP engine
  class K db
  class HUB,CORE external
  style Public_Zone fill:none,stroke:#9E9E9E,stroke-dasharray:5 5
  style DMZ_Zone fill:none,stroke:#EF6C00,stroke-dasharray:5 5
  style Internal_Zone fill:none,stroke:#1565C0,stroke-dasharray:5 5
  style Bank_Zone fill:none,stroke:#6A1B9A,stroke-dasharray:5 5
```

| Boundary | Style | Reason |
|---|---|---|
| App to BFF | Sync. `POST /v1/payments` answers `202` in under 300 ms; the result is pushed (SSE or Web Push). Lookups and step-up verify are sync | The customer needs an instant answer; the outcome comes later |
| BFF to process | Sync command, `202` once the case is committed | The BFF never waits for the outcome; it listens to order events |
| Process to services | Sync, keyed, short (under 2 s) | The BPMN needs the answer to pick the next step |
| `payments` to ACLs | Sync for submit-and-acknowledge, query and holds | The ACL answers "received" in about a second; it never waits for settlement |
| Hub to us | Async events | The hub decides when; it may be seconds or days |
| `payments` to everyone | Async events | One source of truth for the order; many listeners |

## 2. Comparison

| What matters | Request-response end to end | Event-driven choreography | Orchestration (BPMN) plus events, **recommended** |
|---|---|---|---|
| Customer latency | Customer waits for the scheme; a slow hub blocks the screen and threads | Each hop adds an outbox and Kafka delay; no one owns the deadline | `202` at once, push in about 3 to 12 s, of which our event hops cost about 0.5 s |
| Exactly-once money and idempotency | A timeout tempts a retry, and a retry is a second payment | Every service must dedup every event; a missed key spreads | One key per payment at the hub, step keys per call, inbox dedup per consumer |
| Partial failure and compensation | The caller must unwind on the spot, and a crash loses the unwind | Compensation is scattered across listeners; nobody knows it finished | The BPMN runs compensation in reverse order and records each step |
| Hub timeout or UNKNOWN | A blocked call ends in a guess | The order waits for an event that may never come | A timer ends in a status query, never a resend; UNKNOWN is a state with an owner |
| Ordering | Natural inside one call, none across calls | Hard: many topics, no single order | One key (`tenantId:paymentId`) on every payment topic; state machine ignores stale statuses |
| Traceability and audit | Logs only, spread across services | Reconstruct from many topics | One process trace per payment plus the order's event history, linked by UETR |
| Coupling and independent deployment | Callers break when a callee is slow or down | Lowest coupling, highest hidden coupling on event meaning | Commands only where the answer is needed; events everywhere else |
| Testability with `simulated` backends | Easy for the happy path, poor for late and lost answers | Needs the whole mesh running | Each subprocess tests alone; the `simulated` hub scripts late, lost, duplicate and out-of-order statuses |
| Operations for a bank IT team | Simplest to read, worst under load | Hardest: no single place to see a payment | One cockpit view per payment, plus one DLQ and one repair queue to watch |

## 3. Numbers

- **Load.** Design point 100 payments a second (overview section 8); 10x is 1,000 a second.
- **Why not sync to settlement.** PayNow settles in about 2 to 10 s [A]. Holding every request until settlement means 100 x 10 = 1,000 open requests at 1x and 10,000 at 10x, and SWIFT takes hours. A hub brownout with 30 s timeouts makes it 3,000 at 1x. That is the failure this design removes.
- **Sync hops we keep.** The submit acknowledgement is about 1 s p99 [A]: 100 calls in flight at 1x, 1,000 at 10x. That is fine with Java 21 virtual threads, because no database connection is held across the call (T-07).
- **Database.** `payments` runs about 10 short transactions per payment at about 3 ms each: 3 connection-seconds a second at 1x, 30 at 10x. Pool of 10 per replica: 1 replica is enough at 1x; at 10x run 6 replicas (60 connections, 50% busy).
- **Events.** About 15 per payment (12 order events, 3 hub events): 1,500 a second at 1x, 15,000 at 10x. 24 partitions per payment topic allow 24 consumers per group. Kafka is not the limit.
- **Outbox relay.** Polls every 100 ms, 500 rows per batch: up to 5,000 rows a second per relay worker. At 10x `payments` needs 3 workers, each owning a slice of the key hash.
- **Customer latency budget (PayNow, after step-up).** `202` 0.3 s; pre-submission checks 0.8 s; hub acknowledgement 1.5 s; scheme settlement 2 to 10 s [A]; event path back (ACL, Kafka, `payments`, Kafka, BFF push: 4 hops at about 120 ms) 0.5 s. Total about 5 to 13 s p99, set by the scheme, not by us.

## 4. The flow

### 4.1 Happy path, PayNow

Shaded boxes are database transactions. Calls between them hold no transaction and no row lock. The hold is shown as optional: by default the hub checks funds itself (pattern A); a channel hold is placed only when the tenant setting asks for it (pattern B).

```mermaid
sequenceDiagram
  autonumber
  actor C as Customer
  participant BFF as payments-bff
  participant PP as payment-process
  participant IAM as iam
  participant PAY as payments
  participant CA as core-acl
  participant HA as payment-hub-acl
  participant HUB as Bank hub (simulated)
  C->>BFF: PayNow lookup, mobile number
  BFF->>PAY: proxy lookup (sync)
  PAY->>HA: POST /hub/v1/proxy-lookups
  HA-->>PAY: masked name, lookupId
  PAY-->>BFF: masked name
  C->>BFF: POST /v1/payments, Idempotency-Key k1
  BFF->>PP: POST /process/v1/payments, key k1
  rect rgba(232, 245, 233, 0.6)
    Note over PP: TX1 case, paymentId, uetr, start process
  end
  PP-->>BFF: 202 with paymentId
  BFF-->>C: 202, shows Processing
  PP->>PAY: create order, key pay_1 create 1
  rect rgba(232, 245, 233, 0.6)
    Note over PAY: TX order INITIATED then VALIDATED, outbox
  end
  PP->>PAY: reserve limit counter, key pay_1 limit 1
  rect rgba(232, 245, 233, 0.6)
    Note over PAY: TX counter up, outbox
  end
  PP->>PAY: mark PENDING_AUTH
  PAY--)BFF: event pending-auth, push step-up prompt
  C->>BFF: passkey assertion
  BFF->>IAM: verify step-up (sync)
  IAM-->>BFF: verified
  BFF->>PAY: sign order (sync)
  PAY--)PP: event signed, wakes the waiting BPMN
  opt pattern B, channel hold
    PP->>PAY: place hold, key pay_1 hold 1
    PAY->>CA: POST /core/v1/holds, same key, outside any TX
    CA-->>PAY: hold reference
  end
  rect rgba(232, 245, 233, 0.6)
    Note over PAY: TX order AUTHORISED, register row, outbox
  end
  rect rgba(232, 245, 233, 0.6)
    Note over PP: TX arm message catch and status timer, then create the submit job
  end
  PP->>PAY: submit, key pay_1 hub-submit 1
  PAY->>HA: POST /hub/v1/payment-orders, Idempotency-Key pay_1, uetr, validUntil
  HA->>HUB: hub-native order
  HUB-->>HA: accepted ACCP
  HA-->>PAY: 202, hubReference
  rect rgba(232, 245, 233, 0.6)
    Note over PAY: TX order ROUTED, outbox
  end
  HUB--)HA: webhook ACSC settled
  rect rgba(232, 245, 233, 0.6)
    Note over HA: TX inbox on hub message id, message log, outbox
  end
  HA--)PAY: payment-hub.payment.settled.v1
  rect rgba(232, 245, 233, 0.6)
    Note over PAY: TX inbox, order SETTLED, hold CONSUMED by the hub (or released at ACCP if the hub cannot consume it), outbox
  end
  PAY--)PP: payments.order.settled.v1, catch fires
  PAY--)BFF: payments.order.settled.v1
  BFF-->>C: push Sent
  PP->>PAY: notify, then process ends
```

### 4.2 Reject and compensation

A refusal can come at once (the hub refuses at submission) or later (a `pain.002` `RJCT`). Both end in the same compensation. Compensation runs in reverse order of what was done, every step keyed, and a failed step is retried with the same key.

```mermaid
sequenceDiagram
  autonumber
  participant PP as payment-process
  participant PAY as payments
  participant CA as core-acl
  participant HA as payment-hub-acl
  participant HUB as Bank hub (simulated)
  PP->>PAY: submit, key pay_1 hub-submit 1
  PAY->>HA: POST /hub/v1/payment-orders
  alt hub refuses at submission
    HA->>HUB: hub-native order
    HUB-->>HA: RJCT AM04 insufficient funds
    HA-->>PAY: 422 HUB_REJECTED, reason AM04
  else hub accepts, then rejects
    HUB-->>HA: ACCP
    HA-->>PAY: 202
    HUB--)HA: webhook RJCT AC04 closed account
    HA--)PAY: payment-hub.payment.rejected.v1, reason AC04
  end
  rect rgba(255, 235, 238, 0.6)
    Note over PAY: TX order FAILED with reason, outbox
  end
  PAY--)PP: payments.order.failed.v1, catch fires
  Note over PP: pay-compensation-v1 walks completed steps in reverse
  opt pattern B, a hold was placed
    PP->>PAY: release hold, key pay_1 release-hold 1
    PAY->>CA: POST /core/v1/holds/{ref}:release, same key
    CA-->>PAY: released
  end
  PP->>PAY: release limit counter, key pay_1 release-counter 1
  rect rgba(255, 235, 238, 0.6)
    Note over PAY: TX counter down, register updated, outbox compensated
  end
  alt a compensation step keeps failing
    Note over PP: retries with the same key, then incident and four-eyes repair item
    Note over PAY: expiry sweep releases holds and counters of terminal orders as a last line
  end
  PP->>PAY: notify customer with the plain-words reason
```

### 4.3 No status (UNKNOWN): query, never resubmit

Two cases lead here: the submit call times out without an acknowledgement, or the status timer fires with no final status. The hold and the limit counter stay in place until the payment is resolved. "Not found" is final only when the backend declares that its hub honours `validUntil` (capability matrix) and `validUntil` plus a clock-skew grace (profile, default 60 s; the hub's clock where it reports one) has passed. The submission is never resent by `payments`; a hub `PDNG` at any point moves the order to `ROUTED` with `hubPending` (section 4.5).

```mermaid
sequenceDiagram
  autonumber
  participant PP as payment-process
  participant PAY as payments
  participant HA as payment-hub-acl
  participant HUB as Bank hub (simulated)
  participant OPS as Operations (repair queue)
  rect rgba(232, 245, 233, 0.6)
    Note over PP: TX arm catch and status timer (INSTANT 20 s)
  end
  PP->>PAY: submit, key pay_1 hub-submit 1
  PAY->>HA: POST /hub/v1/payment-orders
  HA->>HUB: hub-native order
  Note over HA,HUB: no answer within 5 s
  HA-->>PAY: 504 HUB_TIMEOUT, outcome not known
  Note over PAY: order stays AUTHORISED, submit marked UNCONFIRMED. No retry of the submit
  Note over PP: status timer fires
  loop up to 3 queries, 10 s apart
    PP->>PAY: status query, key pay_1 status n
    PAY->>HA: GET /hub/v1/payment-orders/{endToEndId}
    HA->>HUB: status by our reference
    HUB-->>HA: status or not found
    HA-->>PAY: canonical status
  end
  alt hub has a status
    rect rgba(232, 245, 233, 0.6)
      Note over PAY: TX order ROUTED, SENT, SETTLED or FAILED, outbox
    end
    PAY--)PP: matching order event, flow continues
  else still nothing
    rect rgba(255, 248, 225, 0.6)
      Note over PAY: TX order UNKNOWN, outbox status-unknown
    end
    PAY--)PP: payments.order.status-unknown.v1
    Note over PP: pay-unknown-outcome-v1 waits for an event or polls until the resolution deadline
    alt late hub event or query finds a final status
      HUB--)HA: webhook ACSC or RJCT
      HA--)PAY: payment-hub.payment.settled.v1 or rejected.v1
      PAY--)PP: settled or failed, flow continues
    else not found after validUntil plus 60 s grace, backend honours validUntil
      Note over PAY: the hub refuses anything it first sees after validUntil, so not found is final
      PAY--)PP: payments.order.failed.v1, reason NOT_RECEIVED_BY_HUB, compensation runs
    else not found, backend does not honour validUntil
      Note over PAY: not final: a submission sent in time may still land at the hub. Order stays UNKNOWN
      PP->>OPS: four-eyes repair item at the resolution deadline, T+1 status matching
    else deadline passes, still unknown
      PP->>OPS: four-eyes repair item, T+1 status matching
    end
  end
```

### 4.4 Payment Order states

_Contract: `/api/v2/payment-orders` and the `payments.order.*.v2` events (`authorised.v3`) implement this state model, with the side states placed as in the [ADR-0009](../adr/0009-one-payment-order-variation-by-configuration.md) state table (D-084)._

`SCHEDULED`, `PENDING_REVIEW` and `BLOCKED` from the current model stay as they are and are left out of the diagram. New against ADR-0008: `AUTHORISED` can go to `UNKNOWN` (submit timed out with no acknowledgement), and `UNKNOWN` can go back to `ROUTED` or `SENT` when the hub reports the payment is still in progress. `PDNG` is `ROUTED` with the flag `hubPending` rather than a new state, because the hub has the order exactly as after `ACCP` and every exit is the same; the flag only changes the timer (section 4.5) and the app's wording.

| From | Trigger | To | Event `payments.order.*.v1` |
|---|---|---|---|
| none | order created | `INITIATED` | `initiated` |
| `INITIATED` | eligibility and validation pass | `VALIDATED` | `validated` |
| `INITIATED`, `VALIDATED` | a check, control or limit refuses | `REJECTED` | `rejected` |
| `VALIDATED` | step-up required | `PENDING_AUTH` | `pending-auth` |
| `PENDING_AUTH` | customer signs | `VALIDATED` | `signed` |
| `PENDING_AUTH` | step-up window passes | `EXPIRED` | `expired` |
| `VALIDATED` | controls pass, optional hold placed | `AUTHORISED` | `authorised` |
| `AUTHORISED` | hub accepts (`ACCP`) | `ROUTED` | `routed` |
| `AUTHORISED`, `UNKNOWN` | hub reports pending (`PDNG`): acknowledgement, event or query | `ROUTED`, `hubPending` set | `routed`, `hub-pending` |
| `ROUTED` | hub reports pending (`PDNG`) | `ROUTED`, `hubPending` set | `hub-pending` |
| `ROUTED` with `hubPending` | stand-in deadline passed after one re-arm, still `PDNG` | `ROUTED`, `hubPending` kept | none (repair case `ESCALATED` opened by the process) |
| `ROUTED` with `hubPending` | hub releases it (`ACCP`) | `ROUTED`, `hubPending` cleared | `hub-resumed` |
| `AUTHORISED` | hub refuses at submission | `FAILED` | `failed` |
| `AUTHORISED`, `ROUTED`, `SENT` | no answer after the queries (not while `hubPending`: a pending order stays `ROUTED` and escalates) | `UNKNOWN` | `status-unknown` |
| `ROUTED`, `UNKNOWN` | hub in settlement (`ACSP`) | `SENT` | `sent` |
| `UNKNOWN` | hub says accepted, not yet in settlement | `ROUTED` | `routed` |
| `ROUTED`, `SENT`, `UNKNOWN` | hub settled (`ACSC`) | `SETTLED` | `settled` |
| `ROUTED`, `SENT`, `UNKNOWN` | hub rejected (`RJCT`), or not found after `validUntil` plus grace where the backend honours `validUntil` | `FAILED` | `failed` |
| `UNKNOWN` | resolution deadline passes, or "not found" from a backend that does not honour `validUntil` | `UNKNOWN`, four-eyes repair item | none |
| `SETTLED` | hub return or accepted recall | `RETURNED` | `returned` |

```mermaid
stateDiagram-v2
  [*] --> INITIATED
  INITIATED --> VALIDATED: checks pass
  INITIATED --> REJECTED: check refuses
  VALIDATED --> REJECTED: control or limit refuses
  VALIDATED --> PENDING_AUTH: step-up needed
  PENDING_AUTH --> VALIDATED: signed
  PENDING_AUTH --> EXPIRED: window passed
  VALIDATED --> AUTHORISED: controls pass
  AUTHORISED --> ROUTED: hub accepted or pending
  AUTHORISED --> FAILED: hub refused
  AUTHORISED --> UNKNOWN: submit timed out
  ROUTED --> ROUTED: PDNG sets hubPending, ACCP clears it
  ROUTED --> SENT: hub in settlement
  ROUTED --> SETTLED: hub settled
  SENT --> SETTLED: hub settled
  ROUTED --> FAILED: hub rejected
  SENT --> FAILED: hub rejected
  ROUTED --> UNKNOWN: no answer
  SENT --> UNKNOWN: no answer
  UNKNOWN --> ROUTED: hub accepted or pending
  UNKNOWN --> SENT: hub in settlement
  UNKNOWN --> SETTLED: hub settled
  UNKNOWN --> FAILED: rejected, or not found after validUntil where honoured
  SETTLED --> RETURNED: return or recall
  REJECTED --> [*]
  EXPIRED --> [*]
  FAILED --> [*]
  SETTLED --> [*]
  RETURNED --> [*]
```

### 4.5 Bank in stand-in: `PDNG`

During the core's close of business the hub may accept, store and forward, and answer `PDNG` (D-081). `PDNG` proves the hub has the order, so it ends any doubt about receipt. The `INSTANT` status timer would otherwise turn every such payment into `UNKNOWN` and then a repair item, so while `hubPending` is set the process pauses the service level's status timer and resolution deadline and waits on the stand-in deadline instead (profile `hubPendingDeadline`, default end of the bank's published close-of-business window plus 30 minutes [A]). `validUntil` is a receipt deadline: a hub that stored the order in time releases it after end of day without rejecting it for age (D-083 clarification).

```mermaid
sequenceDiagram
  autonumber
  participant PP as payment-process
  participant PAY as payments
  participant HA as payment-hub-acl
  participant HUB as Bank hub (simulated, end-of-day window)
  rect rgba(232, 245, 233, 0.6)
    Note over PP: TX arm catch and INSTANT status timer, create the submit job
  end
  PP->>PAY: submit, key pay_1 hub-submit 1
  PAY->>HA: POST /hub/v1/payment-orders, Idempotency-Key pay_1, validUntil
  HA->>HUB: hub-native order
  HUB-->>HA: PDNG, stored for forwarding after core end of day
  HA-->>PAY: 202, ackStatus PDNG
  rect rgba(232, 245, 233, 0.6)
    Note over PAY: TX order ROUTED, hubPending true, outbox routed and hub-pending
  end
  PAY--)PP: payments.order.hub-pending.v1
  rect rgba(232, 245, 233, 0.6)
    Note over PP: TX cancel INSTANT status timer, arm stand-in deadline hubPendingDeadline
  end
  Note over HUB: core reopens, hub releases the order
  alt hub releases, then settles
    HUB--)HA: ACCP
    HA--)PAY: payment-hub.payment.accepted.v1
    rect rgba(232, 245, 233, 0.6)
      Note over PAY: TX hubPending false, outbox hub-resumed
    end
    PAY--)PP: payments.order.hub-resumed.v1, re-arm INSTANT status timer
    HUB--)HA: ACSC
    HA--)PAY: payment-hub.payment.settled.v1
    PAY--)PP: payments.order.settled.v1, flow continues
  else hub rejects after end of day, for example AM04
    HUB--)HA: RJCT
    HA--)PAY: payment-hub.payment.rejected.v1
    PAY--)PP: payments.order.failed.v1, compensation runs
  else stand-in deadline passes with no further status
    PP->>PAY: status query, key pay_1 status n
    Note over PP: still PDNG re-arms the stand-in deadline once, then the order stays ROUTED with hubPending and an ESCALATED repair case opens (stuck at the hub); it does not go to UNKNOWN, because the hub has confirmed it holds the order
  end
```

### 4.6 Proxy and QR resolution: which code answers what

Before the customer confirms a PayNow or SGQR payment, `payments` resolves what they typed or scanned and shows the registered name (`POST /api/v1/proxy-lookups`, resolve mode). The request carries a profile `method` and exactly one of `value` (a proxy) or `qrPayload`; the contract enforces this with a `oneOf` of three shapes (by value, by QR payload, and the legacy record mode), so a body with both, neither, or already resolved payee fields is a `422 VALIDATION_FAILED` before any plug-in runs. A QR payload is decoded in `payments`; the proxy type found in it picks the directory method through the decoder's `resolveWith` map (bank-a: `MOBILE` to `PAYNOW_MOBILE`, `NRIC` to `PAYNOW_NRIC`, `UEN` to `PAYNOW_UEN`). Only the directory lookup goes to `payment-hub-acl`.

```mermaid
flowchart TD
  REQ["POST /api/v1/proxy-lookups<br/>partyId, method, value or qrPayload"]:::client --> SHAPE{"exactly one shape?"}
  SHAPE -- no --> E400["422 VALIDATION_FAILED"]:::external
  SHAPE -- yes --> RATE{"party within lookup budget?"}
  RATE -- no --> E429["429 PROXY_LOOKUP_RATE_LIMITED"]:::external
  RATE -- yes --> METHOD{"method in profile?"}
  METHOD -- no --> E1["422 PAYMENT_METHOD_UNKNOWN"]:::external
  METHOD -- "PROXY_DIRECTORY" --> HUB["payment-hub-acl<br/>POST /hub/v1/proxy-lookups"]:::host
  METHOD -- "QR_DECODER" --> DEC{"payload decodes?"}
  DEC -- "no (format, CRC, length)" --> E2["422 QR_PAYLOAD_INVALID"]:::external
  DEC -- yes --> MAP{"proxy type in resolveWith?"}
  MAP -- no --> E3["422 QR_PROXY_TYPE_UNSUPPORTED"]:::external
  MAP -- yes --> HUB
  HUB -- "unknown or not name-checkable" --> E4["422 PROXY_NOT_FOUND"]:::external
  HUB -- found --> KEEP["destination kept in payments,<br/>bound to lookupId and partyId"]:::host
  KEEP --> OK["201 lookupId, masked name, onUs, QrDetails, expiresAt<br/>no account number, no bank code"]:::host
  classDef client fill:#E3F2FD,stroke:#1565C0,color:#16231F
  classDef host fill:#E8F5E9,stroke:#2E7D32,color:#16231F
  classDef external fill:#F3E5F5,stroke:#6A1B9A,color:#16231F
```

| Code | Operation | When |
|---|---|---|
| `422 PAYMENT_METHOD_UNKNOWN` | lookup | `method` is not a method of the tenant's profile |
| `422 QR_PAYLOAD_INVALID` | lookup, order | The payload does not decode as EMVCo merchant-presented (format, length, CRC) |
| `422 QR_PROXY_TYPE_UNSUPPORTED` | lookup, order | The payload decodes, but its proxy type (for example `VPA`) has no entry in the decoder's `resolveWith` map. Separate from `QR_PAYLOAD_INVALID` so the app says "this QR is not supported by your bank", not "invalid QR" |
| `422 PROXY_NOT_FOUND` | lookup | The directory does not know the proxy, or knows it but cannot name-check it; the caller cannot tell the two apart |
| `429 PROXY_LOOKUP_RATE_LIMITED` | lookup | The party has used its lookup budget; retry after `Retry-After` |
| `422 NAME_CHECK_REQUIRED` | order | The payment type has `nameCheck: REQUIRED` and the order has no confirmed `proxyLookupId` |
| `422 PROXY_KIND_NOT_ALLOWED` | order | The kind of the name check (mobile number, NRIC, UEN or QR) is not in `methods` of the payment type in the bank profile (#695) |
| `422 PROXY_LOOKUP_MISMATCH` | order | The lookup belongs to another party, or was not made from the same `qrPayload` or proxy as the order |
| `422 QR_AMOUNT_MISMATCH`, `422 QR_REFERENCE_MISMATCH` | order | The QR fixes an amount or reference and the order sends another |

**Security rules in the contract** (review of #358):

- **The lookup is an opaque reference.** A resolve-mode response carries `lookupId`, the masked name, `onUs`, `qr` and `expiresAt`. It never carries the creditor's account number or bank code, and the proxy value is masked. `payments` keeps the destination, bound to `lookupId` and `partyId`, and routes the order from it. A proxy can therefore never be turned into an account number through this API.
- **The server owns the lifecycle.** In resolve mode the caller cannot send `lookupId`, `expiresAt` or `ttlSeconds`. `payments` generates the id and sets the expiry from its configuration, never more than 24 hours ahead. A caller cannot keep a name check alive, and cannot collide with another lookup; only `payments` renews one, for a payment that was let go after it was held (next section). `partyId` is required: it is the customer the Process layer authenticated, and it carries the binding and the rate limit.
- **Record mode is fenced.** The legacy shape stores fields its caller asserts, so it needs the separate scope `payments:proxy-record`, which no client holds by default. Its field bounds stay as they are inside `/v1` (AP-05; the mode leaves with the next major version), its `expiresAt` must fall within the next 24 hours, and a record-mode lookup never satisfies `nameCheck: REQUIRED`.
- **Errors never echo input.** Problem `detail` and `violations`, logs and events never contain `value`, `qrPayload`, a decoded merchant name or a payee name. `QR_PAYLOAD_INVALID` gives only `FORMAT`, `CRC` or `LENGTH`. `QR_PROXY_TYPE_UNSUPPORTED` never lists the proxy types the bank supports.
- **The decoder is closed.** It checks the CRC (tag 63) before it reads any other tag, accepts at most two levels of nested TLV templates, and never fetches a URL or file named in the payload.

Every code is in `x-horus-error-codes` of the operation, so generated clients list them. A wrong `resolveWith` in a profile is caught earlier: `tools/apply-profile.sh --check` refuses a value that is not a defined `PROXY_DIRECTORY` method whose `proxyType` equals its key (`RESOLVE_WITH_METHOD_UNKNOWN`, `RESOLVE_WITH_NOT_PROXY_DIRECTORY`, `RESOLVE_WITH_PROXY_TYPE_MISMATCH`), a QR decoder without the map (`RESOLVE_WITH_MISSING`) and the map on another plug-in (`RESOLVE_WITH_NOT_QR_DECODER`), and a key that is not a proxy type (`RESOLVE_WITH_KEY_INVALID`). The checker reads YAML without a library, so it fails closed: a shape it cannot read (anchors, aliases, lists, tabs, duplicate keys, a flow mapping on the `methods:` line, nesting deeper than four) fails with `PROFILE_UNPARSED` instead of being skipped. `QR_PROXY_TYPE_UNSUPPORTED` therefore means "the bank chose not to support this proxy type", never "the profile has a typo".

### 4.7 A fresh name check for a payment that was let go

The name check of a held PayNow payment may end before the bank lets the payment go. `payments` then looks the payee up again, once, as part of `:submit-to-hub` (#701, D-156). The end of the first check neither stops the payment nor shortens the time to confirm. A scanned QR, an overseas payment and a payment that was never held keep the end of their check.

```mermaid
sequenceDiagram
  autonumber
  participant PP as payment-process
  participant PAY as payments
  participant HA as payment-hub-acl
  PP->>PAY: submit-to-hub
  Note over PAY: no transaction open, payment was let go
  PAY->>HA: look the payee up again
  HA-->>PAY: new lookupId, registered name, bank, end
  Note over PAY: compare full name, bank and masked name with the confirmed check
  alt same payee
    rect rgba(232, 245, 233, 0.6)
      Note over PAY: TX lock order and lookup, store new lookupId and end, renewal row, claim the submission
    end
    PAY->>HA: submit with exactly this lookupId
    HA-->>PAY: accepted, pays the account of this lookupId
    PAY-->>PP: ROUTED
  else another payee, not registered, a value is missing or no answer
    rect rgba(255, 235, 238, 0.6)
      Note over PAY: TX order FAILED, limit given back, renewal row with the reason, outbox failed
    end
    PAY-->>PP: FAILED with PROXY_LOOKUP_EXPIRED, nothing was sent
  end
```

- **At most three questions.** Each one counts against the order's own cap, and no new one starts after 6 seconds (`payments.proxy-lookup.renewal`), so the answer comes before the process hands an unsent payment to a person. `payments` does not start when this time and one whole hub call exceed 18 seconds.
- **Stops are read again.** The transaction that claims the order reads the kill switch, the freeze and the operator blocks once more. A stop set while the hub was asked ends the payment unsent, with the same general text.
- **One renewal per payment.** When the hub says that nothing was sent, a repeat uses the same `lookupId` while it is valid. A unique index allows one renewal row per payment.
- **The process asks first.** `GET /api/v1/proxy-lookups/{lookupId}` gives the bank's services `renewable`: `true` means no end, `false` ends the payment before the customer is asked to confirm, and without it the end of the check applies.

## 5. Event catalogue

Every event is CloudEvents with `tenantid`, `correlationid`, `causationid` and `uetr` (AP-20). Every payment topic uses the key `tenantId:paymentId`, so all events of one payment land on one partition in order. Hold events in the register are keyed by their payment, not by the hold id, on purpose: they must stay in order with the order events.

| Event | Producer | Consumers | Topic | Key | Triggered by |
|---|---|---|---|---|---|
| `payment-hub.payment.acknowledged.v1` | `payment-hub-acl` | `payments` | `payment-hub-acl.events.v1` | `tenantId:paymentId` | Hub technical acceptance (`pain.002` `ACTC`); records the hub reference only |
| `payment-hub.payment.accepted.v1` | `payment-hub-acl` | `payments` | `payment-hub-acl.events.v1` | `tenantId:paymentId` | Hub accepted (`ACCP`), by webhook, queue or ACL poll |
| `payment-hub.payment.pending.v1` (new) | `payment-hub-acl` | `payments` | `payment-hub-acl.events.v1` | `tenantId:paymentId` | Hub holds it pending (`PDNG`), for example stand-in or store-and-forward during core end of day (D-081) |
| `payment-hub.payment.sent.v1` | `payment-hub-acl` | `payments` | `payment-hub-acl.events.v1` | `tenantId:paymentId` | Hub in settlement (`ACSP`) |
| `payment-hub.payment.settled.v1` | `payment-hub-acl` | `payments` | `payment-hub-acl.events.v1` | `tenantId:paymentId` | Hub settled (`ACSC`) |
| `payment-hub.payment.rejected.v1` | `payment-hub-acl` | `payments` | `payment-hub-acl.events.v1` | `tenantId:paymentId` | Hub rejected (`RJCT`) with canonical reason |
| `payment-hub.payment.returned.v1` | `payment-hub-acl` | `payments` | `payment-hub-acl.events.v1` | `tenantId:paymentId` | Return received by the hub (`pacs.004` or `camt.054`), with the returned amount, which may be less than the original (charges, FX) |
| `payment-hub.recall.answered.v1` | `payment-hub-acl` | `payments` | `payment-hub-acl.events.v1` | `tenantId:paymentId` | Recall answer (`camt.029`) |
| `payment-hub.credit.received.v1` | `payment-hub-acl` | `payments` | `payment-hub-acl.events.v1` | `tenantId:accountId` | Inbound credit advice (`camt.054`); no order exists |
| `payments.order.initiated.v1` | `payments` | `payments-bff` | `payments.events.v1` | `tenantId:paymentId` | Order created |
| `payments.order.validated.v1` | `payments` | `payments-bff` | `payments.events.v1` | `tenantId:paymentId` | Eligibility and validation passed |
| `payments.order.rejected.v1` | `payments` | `payment-process`, `payments-bff` | `payments.events.v1` | `tenantId:paymentId` | A check, control or limit refused |
| `payments.order.pending-auth.v1` | `payments` | `payments-bff` | `payments.events.v1` | `tenantId:paymentId` | Step-up needed |
| `payments.order.signed.v1` (rename of today's `payment.authorised` message) | `payments` | `payment-process` | `payments.events.v1` | `tenantId:paymentId` | Customer signed with step-up |
| `payments.order.expired.v1` | `payments` | `payment-process`, `payments-bff` | `payments.events.v1` | `tenantId:paymentId` | Step-up window passed |
| `payments.order.authorised.v2` (contract of 9 Dec 2026: `authorised.v1` already means "customer signed" and keeps that meaning in parallel with `signed.v1` until `payment-process` moves; AP-22) | `payments` | `payments-bff` | `payments.events.v1` | `tenantId:paymentId` | Controls passed, optional hold placed |
| `payments.order.routed.v1` | `payments` | `payment-process`, `payments-bff` | `payments.events.v1` | `tenantId:paymentId` | Hub accepted (`ACCP`) or pending (`PDNG`); carries `hubPending` |
| `payments.order.hub-pending.v1` (new) | `payments` | `payment-process`, `payments-bff` | `payments.events.v1` | `tenantId:paymentId` | Hub pending (`PDNG`); the process swaps the status timer for the stand-in deadline; app shows "queued by your bank" |
| `payments.order.hub-resumed.v1` (new) | `payments` | `payment-process`, `payments-bff` | `payments.events.v1` | `tenantId:paymentId` | Hub released a pending order (`ACCP` after `PDNG`); the process re-arms the status timer |
| `payments.order.sent.v1` | `payments` | `payments-bff` | `payments.events.v1` | `tenantId:paymentId` | Hub in settlement |
| `payments.order.settled.v1` | `payments` | `payment-process`, `payments-bff`, AML feed | `payments.events.v1` | `tenantId:paymentId` | Hub settled |
| `payments.order.failed.v1` | `payments` | `payment-process`, `payments-bff` | `payments.events.v1` | `tenantId:paymentId` | Hub rejected, or not found after `validUntil` where the backend honours it |
| `payments.order.status-unknown.v1` | `payments` | `payment-process`, `payments-bff`, operations alert | `payments.events.v1` | `tenantId:paymentId` | No answer after the queries |
| `payments.order.returned.v1` | `payments` | `payment-process`, `payments-bff` | `payments.events.v1` | `tenantId:paymentId` | Hub return or accepted recall; carries the returned amount as reported by the hub |
| `payments.order.compensated.v1` | `payments` | `payments-bff`, operations | `payments.events.v1` | `tenantId:paymentId` | Last compensation step done |
| `payments.hold.placed.v1`, `released.v1`, `consumed.v1` (replace `ledger.hold.*`, D-080) | `payments` | operations, audit | `payments.events.v1` | `tenantId:paymentId` | Register row changes state |
| `payments.inbound-credit.received.v1` | `payments` | `payment-process` (alert), `payments-bff` | `payments.events.v1` | `tenantId:accountId` | Hub credit advice applied |
| `payment-process.instance.{started,incident-opened,ended}.v1` | `payment-process` | cockpit, operations | `payment-process.events.v1` | `tenantId:paymentId` | Process lifecycle and incidents |

`ledger.*` events are dropped with the ledger (D-080). `core-acl` publishes nothing in the MVP: holds are synchronous, and hold expiry is found by the register's sweep.

## 6. Rules

1. **Outbox.** Every state change writes its event to the service's outbox in the same transaction. A relay publishes it (Kafka idempotent producer, `acks=all`). No service sends to Kafka from business code.
2. **Inbox.** Every consumer records `(consumer, eventId)` in its own inbox table in the same transaction as its effect. A duplicate is a no-op. `payment-hub-acl` does the same for the hub: it stores the hub's message id, the message log row and the outbox row in one transaction, and only then answers `200` to the hub's webhook.
3. **Idempotency keys end to end.**
   - App to BFF to process: `Idempotency-Key` per customer intent; a replay returns the same `202` and the same `paymentId`.
   - Process to services: `{paymentId}:{subprocess}:{step}:{occurrence}` on every command, including compensation.
   - `payments` to `payment-hub-acl`: `Idempotency-Key = paymentId`, plus `endToEndId` and `uetr`. One payment is submitted once, ever. A hub reject (`RJCT`, or `422` at submission) is final for that order; operations never re-release it, and a retry is a new Payment Order with fresh consent and step-up (clarification of D-082, 9 Dec 2026). An operations re-release (common for SWIFT and high value) would need a new end-to-end id, an attempt-scoped key, maker-checker and an amount threshold, and is a separate decision for later.
   - `payments` to `core-acl`: the step key on place, release and query of a hold; the register stores it before the call.
   - Consumers: dedup on CloudEvents `id`; the state machine also refuses a transition it has already made.
4. **Ordering by order id.** Key `tenantId:paymentId` on every payment topic. One consumer thread per partition. Nobody relies on order across topics: `payment-process` and the BFF listen only to `payments.events.v1`, the single source of truth for the order. The hub may still send statuses out of order, so `payments` ranks them (`ACTC` < `ACCP` = `PDNG` < `ACSP` < `ACSC`, `RJCT` final before settlement, return only after settlement) and logs and drops a status that would go backwards. Between the equal ranks `ACCP` and `PDNG`, the one with the higher `hubSequence` (else the later `statusTime`) sets or clears `hubPending`. A return that arrives before its settlement records both.
5. **Retries and dead letter.**
   - Sync commands from the process: retried with the same key (safe). Hub submission: **never retried by `payments`**, and never re-released by repair. The ACL may resend to its backend only when that backend declares native idempotency on our key or end-to-end id, and never after `validUntil`. A "not found" before `validUntil` proves nothing, so it never justifies a resend.
   - Consumers: 3 attempts with back-off (1 s, 5 s, 30 s), then `<topic>.dlq` and an alert. A payment event in a DLQ is an incident, not a loss: the BPMN timer and its status query still resolve the order.
6. **How a BPMN wait meets a Kafka event.** The catch is armed in the same transaction that creates the send job (parallel fork, spike W79); never put the catch after the send in sequence. A consumer in `payment-process` reads `payments.events.v1`, dedups in its inbox and correlates on `paymentId`. Engine 1.0.0 does not buffer a message, so the consumer retries a correlation 3 times over 5 s, then drops it. That is safe because every wait also has a timer, and a timer always ends in an authoritative read (status query or order read), never in "failed".
7. **Timeouts** (profile defaults, per tenant and service level [A]).

| Wait | Default | On expiry |
|---|---|---|
| BFF to process, process to services | 2 s | Retry with the same key, then incident |
| `payments` to ACL (submit, query, hold) | 5 s | Submit: mark `UNCONFIRMED`, no retry. Others: retry with the same key |
| Status timer, `INSTANT` (PayNow, FAST) | 20 s, then 3 queries 10 s apart | `UNKNOWN` |
| Status timer, `XB_PAYNOW` | 60 s, then 3 queries 20 s apart | `UNKNOWN` |
| Status timer, `HIGH_VALUE` (MEPS+) | 30 minutes, then 3 queries 5 minutes apart | `UNKNOWN` |
| Status timer, `GIRO` | End of the execution date's GIRO cycle | Query, then `UNKNOWN` |
| Status timer, `SWIFT` | 2 business days | Query, then `UNKNOWN` |
| Stand-in deadline while `hubPending` (`PDNG`) | End of the bank's published close-of-business window plus 30 minutes; 4 hours if the window is not published | Query; still `PDNG` re-arms once, then the order stays `ROUTED` with `hubPending` and a repair case `ESCALATED` (raise to the bank) opens; never `UNKNOWN` |
| `validUntil` on the submission, a receipt deadline | `INSTANT` 15 minutes; `XB_PAYNOW` 15 minutes and never later than the FX quote's expiry; `HIGH_VALUE`, `GIRO`, `SWIFT` the cut-off of the requested execution date for that service level (and for `SWIFT` never later than the FX quote's expiry) | The ACL sends nothing after it. Where the backend honours it, "not found" after it plus the grace is final: `FAILED`, reason `NOT_RECEIVED_BY_HUB`. Otherwise "not found" is never final |
| Clock-skew grace on `validUntil` | 60 s; the hub's clock where it reports one | "Not found" is read only after `validUntil` plus the grace |
| UNKNOWN resolution deadline | `INSTANT` 30 minutes; `XB_PAYNOW` 60 minutes; `HIGH_VALUE` end of the business day; `GIRO` T+1 business day; `SWIFT` 5 business days. Always later than `validUntil` plus the grace | Four-eyes repair item; T+1 status matching |
| Step-up | 300 s | `EXPIRED` |
| Channel hold expiry at the core (pattern B) | Longer than both the resolution deadline and 2 x `hubPendingDeadline` (the stand-in wait with its one re-arm); a tenant may not set it shorter | Register sweep releases holds of terminal orders |

## 7. What this changes in the ACL contract

1. **Submit is "accept and acknowledge", never "wait for settlement".** `POST /hub/v1/payment-orders` answers `202` with `hubReference` and `ackStatus` within the 5 s timeout, or `422` with a canonical reason, or `504 HUB_TIMEOUT` meaning "outcome not known". `Idempotency-Key = paymentId` is required.
2. **New field `validUntil` on the submission, a receipt deadline, not an execution deadline.** A hub that honours it refuses any submission it first sees after that time, but may execute a stored-and-forwarded order it received in time after end of day. The ACL never sends after it. "Not found" is a safe, final failure only when the backend declares that its hub honours `validUntil`; the ACL alone cannot make it final, because a submission it sent in time can still land later. For cross-border service levels, `validUntil` is never later than the FX quote's expiry, so a late receipt never executes at a stale rate.
3. **New optional field `holdReference` on the submission (pattern B).** A hub that can consume the channel hold does so on debit. A hub that cannot: `payments` releases the hold once the hub accepts (capability matrix row "Hub consumes a channel hold").
4. **Status is pushed as events first.** `payment-hub-acl` publishes the canonical events in section 5 whatever the backend. A backend with no push is polled by the ACL, which emits the same events, so `payments` never knows the difference (capability matrix row "Status push").
5. **One status shape for events and queries.** `GET /hub/v1/payment-orders/{endToEndId}` returns the same fields as the events: `paymentId`, `endToEndId`, `uetr` (the hub's, recorded against `paymentId`, where it assigns its own), `hubReference`, `hubStatus`, canonical `reasonCode`, `statusTime`, `hubSequence`, and `NOT_FOUND` with `final: true` only once `validUntil` plus the grace has passed and the backend honours `validUntil`; otherwise `final: false`.
6. **New `pending` status (`PDNG`)**, ranked equal to `ACCP`, possible as the submit acknowledgement, an event or a query answer, and an `availability` answer that says whether the bank is in stand-in, so the app can say "queued by your bank" during core end of day (D-081).
7. **Reason codes never tip off.** Sanctions, regulatory and fraud codes (`RR04`, `FRAD`, sanctions holds) map to the generic customer text `PAYMENT_BLOCKED`, as `pay-screening-v1` already does.
8. **The ACL has a small database:** inbox on the hub's message id, message log keyed by `paymentId` and UETR, outbox. It acknowledges a hub webhook only after that commit.
9. **`core-acl` holds stay synchronous.** `POST /core/v1/holds` with a key, `GET /core/v1/holds?reference=` for query-before-retry, and `:release`, all keyed. No events from `core-acl` in the MVP.
10. **Proxy lookups resolve one proxy type per call.** `POST /hub/v1/proxy-lookups` receives the proxy type and value of a `PROXY_DIRECTORY` method, never a QR payload: `payments` decodes SGQR and picks the method through `resolveWith` (section 4.6), so a QR proxy type the bank does not support (`QR_PROXY_TYPE_UNSUPPORTED`) and an undecodable payload (`QR_PAYLOAD_INVALID`) never reach the ACL. The ACL answers an unknown proxy with `404 PROXY_NOT_FOUND` (`libs/adapter-sdk/api/payment-hub-acl.yaml`, `lookupProxy`), which `payments` returns to its caller as `422 PROXY_NOT_FOUND`. The proxy value is personal data and stays in the body, never in a URL, a log line or an event.
11. **The `simulated` backends get a control API for the event cases:** late, lost, duplicate and out-of-order statuses, a submit that times out but was received, "not found" before and after `validUntil`, a hub that does or does not honour `validUntil`, `PDNG` as acknowledgement, event or query answer during an end-of-day window followed by `ACCP`, `ACSC` or `RJCT`, and a return after settlement.

## 8. Decisions needed from the product owner

1. Approve the hybrid line in section 1: synchronous commands up to the hub's acknowledgement; events from the hub and from `payments` outward.
2. Confirm that D-080 means the hub checks funds by default (pattern A) and a channel hold through `core-acl` is an optional tenant setting for orders that wait (approval or future date), as the D-077 proposal said.
3. Accept `validUntil` as a contract rule: with it, an order the hub never received fails safely after the deadline; a bank hub that cannot honour it sends every such order to the four-eyes repair queue instead. (Clarified 9 Dec 2026: the ACL alone cannot make "not found" final; see section 7 item 2.)
