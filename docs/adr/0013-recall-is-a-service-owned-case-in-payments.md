# ADR-0013: Recall in M4 is a service-owned case in `payments`; the move to the Process Engine has stated conditions

- Status: Proposed (architecture, 2026-12-16), to be accepted by the product owner. Written to resolve the blocking finding on #514 (review 6370971702). Refines ADR-0007 (families) and ADR-0008 (the channel stops at the hub); does not change either decision.
- Date: 2026-12-16
- Deciders: architecture (proposes), product owner (accepts)
- Scope: `services/payments` (`RecallService`, `pay_recall`, `pay_recall_audit`, a retry sweeper, `payments.recall.*`), `docs/architecture/payment-process-design.md` (families), ADR-0007 (family list), `services/payments/README.md`
- Related: D-113 (recall rules), D-123 (this decision), ADR-0003 (configurable payment process), ADR-0007 (`payment-inbound-return`, feature switch `recalls`), ADR-0008 (recall request goes to the hub), D-022 (downward calls only)

## Context

ADR-0007 lists `payment-inbound-return` as the family that handles "inbound `pacs.004` returns and `camt.056`/`camt.029` recall settlements", and the code comment in `V40__m4_returns_recalls_alerts.sql` says a Process Engine instance `pay-recall-v1` "drives the case to the hub and back". The M4 build (#319) does not do that. `RecallService` in `payments` owns the case end to end: it keeps the state in `pay_recall`, takes the operator decision, calls the hub through `HubRecalls`, and applies the hub's answer from `payment-hub.recall.answered.v1`. No process definition `pay-recall-v1` exists in `process/payment-process`. The design documents and the code therefore disagreed, with no recorded reason. This ADR records which one is right for M4, and when that changes.

Facts about the case:

- Recall is rare and slow. It is a request the receiving bank must agree to (FAST and PayNow are irrevocable, D-113), inside a 30-day window, for two payment types. At the digital bank's planned volume it is a handful of cases a day, so throughput is not a driver.
- The case has one human step (an operator approves or rejects, never the identity that asked) and one external step (the hub). It has no timers of its own, no parallel branch and no sub-process.
- The order is already `SETTLED` when a recall starts. An accepted recall arrives as a hub return, which `ReturnService` applies to the order (#320). The money movement is the hub's and the core's, not a HORUS ledger posting (ADR-0008, D-080), so there is nothing to compensate in a saga.
- The hub call is a network call. It must not hold a database transaction or a row lock.

## Options considered

| Option | For | Against |
|---|---|---|
| A. Service-owned case in `payments`, with a sweeper (chosen for M4) | Matches what is built and tested. One local transaction per state change (row, audit row, outbox event). No new process definition, no cross-service call to start a case, no second place where the state lives. The four-eyes rule is a database `CHECK` plus a service check. Fewer moving parts to operate in the first release | The approval path is code, not a model, so a bank cannot reshape it without a code change. Retry of a lost hub call needs a sweeper that this service owns. Departs from the family list in ADR-0007 |
| B. Process Engine definition `pay-recall-v1` under `payment-inbound-return` now | Consistent with ADR-0007. The approval step is a user task a bank can adapt. Cockpit shows the instance | The case already has its own table and audit, so the engine instance would be a second copy of the state or a thin wrapper around calls into `payments`. Starting an instance is a call from `payments` to `payment-process`, an upward call in the layer rule (D-022), or an event round trip. A rebuild of #319 for no behaviour a customer or operator can see. The engine's timers are not needed |
| C. Hybrid: `payments` owns the state, the engine owns only the hub call and retry | Retry becomes engine job retry | Splits one short case across two services and two failure domains. The idempotency key (the recall id) would have to be honoured in both. Worse than A for the same behaviour |

Chosen: A for M4. It is a deliberate, recorded exception to the family list of ADR-0007, limited to outbound recall. Inbound returns (`pacs.004` from the hub) remain in `payment-inbound-return` as ADR-0007 says; they are applied by `payments` as hub events (#320) and are not changed here.

## Decision

1. **Ownership.** `payments` owns the recall case: table `pay_recall`, append-only `pay_recall_audit`, the REST surface (`/api/v1/payment-recalls`, customer and operator routes) and the events `payments.recall.{requested,approved,rejected,sent,accepted,refused}.v1`. No other service reads or writes these tables.
2. **States.** The state machine is the one in the diagram below. Every transition is one local transaction that writes the row, one audit row and one outbox event, and is guarded by `SELECT ... FOR UPDATE` on the case row. At most one open case per payment (partial unique index `pay_recall_open_payment`).
3. **Four eyes.** The customer is the maker (`maker_id`). An operator with `svc:payments.callback-ops` approves or rejects, and is never the maker: checked in `RecallService.decide` and by `CHECK (checker_id IS NULL OR checker_id <> maker_id)` in `pay_recall`. A replay of the same decision by the same operator returns the stored result. A second decision on a decided case is `409 RECALL_STATE_CONFLICT`. A rejection needs a reason.
4. **Hub call outside the transaction.** `send` does three steps. (a) It reads the case with no lock. (b) It calls the hub through `HubRecalls` with the recall id as the hub's idempotency key, with no transaction open and no row lock held; the call has a short timeout (profile `hub.timeout`, default 3 s). (c) It opens a new transaction, takes the row lock, checks the case is still `APPROVED`, and records the outcome: `SENT` (with the hub recall id), `REFUSED` (hub refused at intake, with its code), or no change when the hub is unavailable. No connection from the pool is held during (b).
5. **Sweeper for `APPROVED` cases the hub has not accepted.** The inline `send` after approval is a best effort. If the hub is down, or the process stops between the approval commit and the hub answer, the case stays `APPROVED`. A scheduled job in `payments` (adapter `in/scheduler`, like `HoldReleaseJob`) finds cases that are `APPROVED` and older than a grace period, locks a batch with `FOR UPDATE SKIP LOCKED` so replicas do not collide, releases the lock, and calls the same `send` path. Because the hub key is the recall id, a repeat after a lost answer cannot ask twice. Defaults, all profile values under `payments.recall.send-retry`: `interval` 30 s, `grace` 15 s, `batch` 50, `maxAge` PT24H. A case still `APPROVED` after `maxAge` is not rejected by the machine; the job raises an operator alert (`payments.recall.stuck.v1`) so a person decides. The job is on whenever `payments` runs, even when the `recalls` switch is off, so that cases approved earlier are drained.
6. **Answers from the hub.** `payment-hub.recall.answered.v1` is applied once per event id (first-seen check on the hub event id) to the `SENT` case matched by hub recall id, or by payment when the hub omits it. An accepted recall ends the case `ACCEPTED`; the money comes back as the hub's return, applied to the order by #320. A refusal ends it `REFUSED` with the hub's reason.
7. **Feature switch stays.** `recalls` remains a feature switch in the bank profile (ADR-0007 decision 9, `features.recalls`, default `true`), resolved into `payments.recall.enabled`. When `false`: `POST /api/v1/payment-recalls` answers `422 RECALL_NOT_ALLOWED` and the "may I recall" read says no; operator approve and reject and the sweeper still work for cases already open; nothing is deleted. The switch is not a money-safety stage and may be turned off by any bank. Per-type and per-kind allowance stays in `payments.recall.allowed-kinds`, the window in `payments.recall.window-days` (30), reasons in `payments.recall.reasons` (D-113).
8. **Move to the Process Engine.** Recall moves to `payment-inbound-return` (or a sibling family `payment-outbound-recall`) on the Process Engine when any one of these is true:
   - a bank or tenant needs a different approval path that configuration of `allowed-kinds`, `reasons` and the operator role cannot express (for example two approvers above an amount, an approver per business unit, or a time limit on the approval);
   - the case gains a wait state of its own that the hub's answer does not end, for example the hub's follow-up or investigation messages, or an operator-initiated recall from a dispute (W108b), so that more than one human step or a timer is needed;
   - a second accelerator needs to start or observe the same case through a public API (M5 back office, disputes);
   - the state machine grows beyond the six states and two operator actions below, or a transition needs compensation;
   - the sweeper becomes a source of incidents that the engine's job retry would remove.
   
   How the move is done, so that it costs a migration and not a rebuild: `pay_recall` stays the system of record and the customer and operator APIs do not change. `payments` starts the engine instance through the public Process Engine API with the recall id as business key (a downward call, D-022) and the instance drives approve, hub call and answer through calls to `payments`. `pay_recall_audit`, the events and the idempotency key are unchanged. The sweeper is removed only after the engine's job retry has run in production for one release. A new ADR supersedes this one at that time.

## States of a recall

```mermaid
stateDiagram-v2
  direction LR
  [*] --> REQUESTED: customer asks (maker)
  REQUESTED --> APPROVED: operator approves (checker is not maker)
  REQUESTED --> REJECTED: operator rejects with reason
  APPROVED --> SENT: hub accepted the request (inline or sweeper)
  APPROVED --> REFUSED: hub refused at intake
  APPROVED --> APPROVED: hub unavailable, sweeper retries
  SENT --> ACCEPTED: camt.029 accepted, return applied to order
  SENT --> REFUSED: camt.029 refused
  REJECTED --> [*]
  ACCEPTED --> [*]
  REFUSED --> [*]
```

| From | Trigger | To | Event | Guard |
|---|---|---|---|---|
| (none) | customer request | `REQUESTED` | `payments.recall.requested.v1` | order `SETTLED`, inside window, type and creditor kind allowed, `recalls` on, no open case |
| `REQUESTED` | operator approve | `APPROVED` | `payments.recall.approved.v1` | checker differs from maker |
| `REQUESTED` | operator reject | `REJECTED` | `payments.recall.rejected.v1` | checker differs from maker, reason present |
| `APPROVED` | hub accepts the request | `SENT` | `payments.recall.sent.v1` | recall id as hub key |
| `APPROVED` | hub refuses at intake | `REFUSED` | `payments.recall.refused.v1` | hub code recorded |
| `APPROVED` | hub unavailable | `APPROVED` | none | sweeper retries; `maxAge` raises `payments.recall.stuck.v1` |
| `SENT` | `recall.answered` accepted | `ACCEPTED` | `payments.recall.accepted.v1` | once per hub event id |
| `SENT` | `recall.answered` refused | `REFUSED` | `payments.recall.refused.v1` | once per hub event id |

## The send step and the transaction boundary

The shaded rectangles are the only places a database transaction is open. The hub call sits between them.

```mermaid
sequenceDiagram
  autonumber
  participant OP as Operator
  participant PAY as payments
  participant DB as payments DB
  participant HUB as payment-hub-acl
  participant SW as Sweeper
  rect rgb(232, 245, 233)
  Note over PAY,DB: Transaction 1: decide
  OP->>PAY: approve recall
  PAY->>DB: lock case, REQUESTED to APPROVED, audit, outbox
  end
  rect rgb(255, 248, 225)
  Note over PAY,HUB: No transaction, no row lock
  PAY->>HUB: request recall (key = recall id, timeout 3 s)
  HUB-->>PAY: accepted, hub recall id
  end
  rect rgb(232, 245, 233)
  Note over PAY,DB: Transaction 2: record outcome
  PAY->>DB: lock case, still APPROVED, to SENT, audit, outbox
  end
  Note over SW,HUB: If the hub or the process failed above, the case stays APPROVED
  SW->>DB: select APPROVED older than grace, SKIP LOCKED
  SW->>PAY: send again (same key)
  PAY->>HUB: request recall (key = recall id)
  HUB-->>PAY: accepted or already known
  rect rgb(232, 245, 233)
  Note over PAY,DB: Transaction 3: record outcome
  PAY->>DB: lock case, to SENT, audit, outbox
  end
```

Numbers. Pool: transactions 1 to 3 each hold a connection for a few milliseconds; the hub call holds none. At 10 times the planned volume (about 100 cases a day) the sweeper's batch of 50 every 30 s is idle almost always. Worst case is a hub outage: 50 cases times a 3 s timeout is 150 s of calls per tick on one replica, which is longer than the 30 s interval, so the job runs calls with a concurrency of 5 and stops the tick when the first call times out (circuit-style: one failure ends the batch). Lock contention: the only hot row is the case itself, and two replicas never wait on each other because of `SKIP LOCKED`.

## Consequences

- The design documents now match the code, with a reason. ADR-0007's family list gets a pointer to this ADR.
- The sweeper is required, and it does not exist yet in the M4 build. It is tracked as requirement TR-PAY-RCL-05 and must merge with #514 or the case can be stranded `APPROVED` after a hub outage. The switch wiring (`recalls` into `payments.recall.enabled`) is TR-PAY-RCL-06, also not yet in the code.
- The comment in `V40__m4_returns_recalls_alerts.sql` that says an engine instance `pay-recall-v1` drives the case is wrong after this ADR and should be corrected in the code change that lands the sweeper (not in this documentation change).
- A bank that needs a different approval path today asks for a code change or waits for the move in decision 8. This is accepted for the first release because configure-then-extend still holds for the values that matter (window, kinds, reasons, role, retry timing).
- Risks: (1) a case stranded `APPROVED` if the sweeper is off, mitigated by `maxAge` alert and a test that fails the build if the job is not registered; (2) the hub call and outcome record can leave a `SENT`-at-hub case `APPROVED` locally if the process stops after the hub accepts, mitigated by the hub treating the repeat of the same key as already known (hub ACL contract, idempotent by recall id).

## Requirements

| Id | Requirement | Test name (proposed) |
|---|---|---|
| TR-PAY-RCL-01 | A decision by the maker is refused `422 FOUR_EYES_REQUIRED`; the database rejects `checker_id = maker_id` | `recallDecisionBySameIdentityIsRefused` |
| TR-PAY-RCL-02 | The hub call runs with no open transaction and no row lock | `hubCallRunsOutsideTransaction` |
| TR-PAY-RCL-03 | A repeat of `send` for the same case never asks the hub for a second recall (same key) | `sendTwiceAsksHubOnce` |
| TR-PAY-RCL-04 | A hub answer is applied once per event id | `hubAnswerAppliedOnce` |
| TR-PAY-RCL-05 | An `APPROVED` case the hub has not accepted is retried by the sweeper after `grace`, in batches, with `SKIP LOCKED`; after `maxAge` it raises `payments.recall.stuck.v1` and is not auto-rejected | `sweeperSendsStrandedApprovedRecall`, `sweeperRaisesStuckAfterMaxAge` |
| TR-PAY-RCL-06 | With `features.recalls` off a new request is `422 RECALL_NOT_ALLOWED`; open cases are still decided, sent and drained | `recallsOffRefusesNewRequests`, `recallsOffStillDrainsOpenCases` |
