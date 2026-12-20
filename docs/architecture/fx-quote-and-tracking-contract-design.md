# Firm FX quotes, tracking and the movable simulator clock

_Author: Kiến (program architect). Date: 16 Dec 2026, revised 20 Dec 2026 after the security and domain reviews of PR #519. Issues: #351, #352 (blocks #337, M6) and #353 (blocks #337, M6). Contracts: [`payment-hub-acl.yaml`](../../libs/adapter-sdk/api/payment-hub-acl.yaml) 1.3.0, [`events/payment-hub-acl.yaml`](../../libs/adapter-sdk/api/events/payment-hub-acl.yaml) 1.3.0, hub [`simulator-control.yaml`](../../adapters/payment-hub-acl/api/simulator-control.yaml) 1.4.0, core [`simulator-control.yaml`](../../adapters/core-acl/api/simulator-control.yaml) 1.2.0. All changes are additive (minor)._

## 1. #352: a firm quote before an overseas payment

`POST /hub/v1/fx-quotes` takes the service level (`SWIFT` or `XB_PAYNOW`), the amount the beneficiary is to receive and the currency of the account to debit. It answers a quote id, the rate as a decimal string, the converted amount, the validity (`quotedAt`, `expiresAt`) and the rate again as the bank shows it (`displayRate`) and one fee option per charge bearer (`OUR`, `SHA`, `BEN`), each with the total to debit. It is a query: no idempotency key, `Cache-Control: no-store`, scope `read`.

The submission names the quote in `fxQuoteId` and the bearer in `creditor.chargeBearer` (`DEBT` is `OUR`, `SHAR` is `SHA`, `CRED` is `BEN`). An overseas order (`XB_PAYNOW`, `SWIFT`) must name a quote; the rules of what a quote is bound to, and that it is used once, are in section 1.1. The hub refuses the order before it exists when the quote is missing, unknown, lapsed, used, mismatched or the amount is over the corridor's cap. These are **problem codes** (`FX_QUOTE_REQUIRED`, `FX_QUOTE_UNKNOWN`, `FX_QUOTE_EXPIRED`, `FX_QUOTE_USED`, `FX_QUOTE_MISMATCH`, `CORRIDOR_CAP_EXCEEDED`, and `FX_PAIR_NOT_SUPPORTED` on the quote call), not new `ReasonCode` values: a new value of a response enum breaks a client that switches on it, and the contract is additive. A refused order is final (`REJECTED`); the customer asks for a new quote and pays with a new payment id.

### 1.1 What a quote is bound to

A quote is a treasury commitment for one deal. The hub keeps it under the tenant of the token (a quote of another tenant is unknown) and records the customer, the debit account (which fixes the debit currency), the amount (which fixes the corridor) and the service level it was taken for. The order must name the same `debtor.customerId` and `debtor.accountId`, amount and service level; any difference is `422 FX_QUOTE_MISMATCH`. The hub checks, in this order: required, known, used, expired, matching, corridor cap.

It is **single use**. The check and the consumption happen under one lock, at the moment the hub creates the order, so two concurrent orders on one quote cannot both pass: the second is `422 FX_QUOTE_USED`. A replay of the same payment (same `Idempotency-Key`, same `endToEndId`) returns the first answer and is not a reuse. A quote on an order that the hub then rejects is spent; the customer gets a new quote. A quote on an order the hub never received (a lost submission) is not spent. An order that reaches the hub late after a timeout is dropped if its quote went to another order meanwhile.

`payments` sends `customerId` and `debtorAccountId` on the quote call and `debtor.customerId` on the submission. The ACL also refuses an overseas order with no `fxQuoteId` itself (`422 FX_QUOTE_REQUIRED`), before it writes anything, so a backend that forgets to check cannot be bypassed.

Decisions D-131 to D-138 shape the contract as follows.

| Decision | In the contract |
|---|---|
| D-133 hold per route | The life of a quote is a tenant setting per service level: 60 seconds for `XB_PAYNOW`, 120 for `SWIFT`, 180 at most (a larger value is refused at startup). The server decides expiry; `expiresAt` is the truth and a countdown is display only. |
| D-134 fees are tenant configuration | The fee table carries an effective date and may differ per tenant (`acl.payment-hub.simulated.fx.tenants.<tenant>`). The simulator's figures (SWIFT 35.00, 15.00, 0.00; PayNow 0.50) are placeholders for a demo and not a price list; the real amounts are Luong's decision and are not in any seed. |
| D-135 "about" for BEN | `FxFeeOption.estimate` is true for `BEN`, where the intermediary fees are not known exactly; `OUR` is fixed. `XB_PAYNOW` offers one option (`SHA`). |
| D-132 corridor cap | Keyed by **corridor**, the currency the beneficiary receives (a cap may also name a service level; `*` is every corridor), because India, Malaysia and Thailand each have their own scheme limit and each changes alone. Over the cap the hub answers `422 CORRIDOR_CAP_EXCEEDED` on the quote call **and again when the order is accepted**, on the submitted amount; a quote does not carry a larger amount (the quote is bound to the amount, and a cap lowered since the quote also refuses). It is a refusal: no splitting. It is a per-payment check only: the daily and per-customer limits, what was sent today and the "send by bank transfer" link belong to `payments`, which enforces them on the server. The simulator's default is SGD 1,000.00 per payment for INR, MYR and THB over `XB_PAYNOW`. |
| D-131 purpose per corridor | `purposeCode` stays optional on the submission. Whether a corridor asks is its profile in `payments`. |
| D-136 recipient identifier per corridor | No contract change: the proxy types (`MOBILE`, `NRIC`, `UEN`, `VPA`, `FOREIGN_MOBILE`) exist, and a further type (a national ID for DuitNow or PromptPay) is an additive change when that corridor is built. The simulator seeds a UPI address and Malaysian and Thai mobile numbers, all synthetic. |
| D-137 at most four steps, no compliance step | An **allowlist**, not a denylist (section 2). The ACL shows only the steps in `acl.payment-hub.tracking-visible-steps` (default `SENT`, `AT_INTERMEDIARY`, `CREDITED`); every other hub step, whatever its name or case, becomes the neutral `IN_PROGRESS` with no agent. The customer ladder has at most four steps and `sequence` is its rank, not the hub's number. The raw step stays in the ACL's message log for operations and compliance, in no event. |
| D-138 rate direction | `displayRate` gives the pair the way the bank quotes it ("1 US$ = S$1.3412" or "S$1 = Rs 62.1118"), set per pair (`Rate.displayBase`). It is display only; amounts come from `rate`. |

**Amount rules.** The quoted `amount` is what is sent. What the beneficiary receives is exactly that only under `OUR` (the customer pays all charges). Under `SHA` and `BEN` the intermediary and beneficiary-bank deductions reduce the credited amount, so the customer text says "the amount credited may be lower"; `FxFeeOption.estimate` is true for `BEN`, where the deduction is not known. The `rate` is the customer rate (mid plus the bank's margin), not the mid rate, so the FX result the core posts is the difference to the mid rate. Rounding is applied once, to the converted amount, to the minor unit of the debit currency, `HALF_UP` by default. A treasury that rounds against the customer so the bank is never short sets the mode in the hub profile (`acl.payment-hub.simulated.fx.rounding`, a bank's choice); fees are whole minor units. Money is never a float: the rate is a string.

```mermaid
sequenceDiagram
  autonumber
  actor C as Customer
  participant PAY as payments
  participant HA as payment-hub-acl
  participant HUB as Bank hub (simulated)
  participant CA as core-acl
  C->>PAY: pay USD 1,000.00 from an SGD account
  PAY->>HA: POST /hub/v1/fx-quotes (customer, debit account)
  HA->>HUB: quote(SWIFT, USD 1000.00, SGD, customer, account)
  HUB-->>HA: rate, converted, fee options, expiresAt
  HA-->>PAY: quote
  PAY-->>C: show rate, fee options, countdown
  C->>PAY: confirm with a fee option
  PAY->>HA: POST /hub/v1/payment-orders (fxQuoteId, chargeBearer)
  HA->>HUB: submit with quote
  alt quote firm, matching and unused
    Note over HUB: one lock: check, then consume the quote and create the order
    HUB-->>HA: ACTC
    HA->>CA: hold the quote total in SGD
    HA-->>PAY: 202 acknowledged
  else missing, unknown, lapsed, used or mismatched, or over the cap
    HUB-->>HA: refusal
    HA-->>PAY: 422 FX_QUOTE_* or CORRIDOR_CAP_EXCEEDED
  end
  Note over HA,HUB: no database transaction is open during any hub call
```

## 2. #353: tracking and a clock you can move

An overseas payment is tracked after the hub accepts it for settlement. Each step is one event `payment-hub.payment.tracked.v1` (key `tenantId:paymentId`, step open and extensible: `SENT`, `AT_INTERMEDIARY`, `CREDITED`, a bank, a sequence and the time of the step), deduplicated by the hub message id like every push. The status query returns the last step in `lastTrackingStep`, so a caller that missed an event reads it. Tracking is a view: it never changes the payment status.

**What a customer sees (D-137).** The hub names its steps freely, so a denylist cannot be complete: `KYC_REVIEW`, `HOLD`, `compliance_hold` and `AML_REVIEW_2` all get past a list of five names. The ACL therefore keeps an allowlist and maps every other step to `IN_PROGRESS`. Names are compared trimmed and case-insensitively. The customer ladder is `SENT` 1, `IN_PROGRESS` 2, `AT_INTERMEDIARY` 3, `CREDITED` 4 (at most four; the profile refuses more at startup). `sequence` is the ladder rank, so no gap in the hub's numbering reaches the customer, and a consumer that drops a step whose sequence is not higher than the one it holds shows `IN_PROGRESS` only between `SENT` and the next listed step. The neutral step carries no agent, since the agent could be the screening party. The raw step, with the hub's number and message id, is appended to the ACL's message log (`TRACKED`) for operations and compliance; no event and no API field carries it. `payments` needs a generic "taking longer than usual" wording for a long `IN_PROGRESS` or a silent `AT_INTERMEDIARY`, so a quiet tracker does not turn into branch calls. A tracker with no answer (gpi "no tracking available") shows no step, not an error. The status query shows the last raw step mapped the same way, so after a late neutral step it shows `IN_PROGRESS`, a safe state.

**What a customer never sees.** The report, the status query and the recall view carry the hub's ISO `isoReasonCode` next to the canonical `reasonCode`. They are service and staff interfaces of `payments` and reconciliation, never a customer channel, and the field descriptions say so. Only `payments` decides what a customer is told, and it must not relay `isoReasonCode`: a compliance reason such as RR04 on a rejected order is what the customer must not see.

The simulator's clock is **the service's, not the tenant's**: one forward-only offset on the system clock, moved by `POST /hub/v1/simulator/clock:advance` (1 second to 31 days). The hub first moves the linked core's clock (`POST /core/v1/simulator/clock:advance`), so if the core is unreachable nothing moves and the answer is `503`; it then moves its own and runs every step that fell due, in order of due time. Quote life, report snapshot life and tracking steps all follow this clock, so a demo moves a day in a call and a test needs no sleeping. The control exists only under the `simulator` profile with `control-enabled` on.

```mermaid
sequenceDiagram
  autonumber
  actor D as Demo or test
  participant HA as payment-hub-acl
  participant HUB as Bank hub (simulated)
  participant CA as core-acl
  D->>HA: POST /hub/v1/simulator/clock:advance (1 day)
  HA->>HUB: advance
  HUB->>CA: POST /core/v1/simulator/clock:advance
  CA-->>HUB: core clock moved
  Note over HUB: the clock moves only after the core did
  HUB->>HUB: run due steps in due order
  HUB-->>HA: push AT_INTERMEDIARY
  rect rgb(232, 245, 233)
    Note over HA: one short transaction: dedupe by hub message id, outbox row
    HA->>HA: record, publish payment.tracked.v1
  end
  HA-->>D: now, businessDate, stepsRun
```

## 3. #351: the daily order report, reconciliation and closed days

The report is for reconciliation staff and the services that serve them. It carries the hub's ISO reason code and is never shown to a customer.

**Control totals tie to what a bank holds.** `controlTotals` has the order count and, per status class, the count and the sum per currency: `SETTLED` (`ACSC`) ties to the hub's settlement statement and the settlement or nostro GL; `IN_FLIGHT` (`ACTC`, `ACCP`, `PDNG`, `ACSP`) to the open queue; `REJECTED` and `RETURNED` to their own lines. `amounts`, the sum over all four, ties to nothing a bank holds; it and `businessDateClosed` are the 1.2.0 fields, which stay (deprecated) because removing a required response property breaks a client, and the contract gate refuses it. `dayStatus` and `byStatusClass` are the additive replacements.

**A closed day is not final.** `dayStatus` is `OPEN` or `CLOSED_PROVISIONAL`. `CLOSED_PROVISIONAL` means the day's orders are complete. A return (`RETURNED` after settlement, a late SWIFT return) arrives after close; it is not a new line but a status change of the original order, reported under the **business date of the original order**, with the return time as `statusAt`. The next snapshot of that date then has a different `SETTLED` and `RETURNED` line and a later `lastChangeAt`; reconciliation compares `lastChangeAt` with the one it matched and re-reconciles the difference. A return is reconciled as a new item against the return date or the return's reference in the bank's own books.

**Cut-off and rail.** `cutOffAt` is the end of the business date on the hub's clock; the simulator's rails run 24 hours, so it is local midnight. A real hub reports its own: FAST and PayNow run all day, GIRO and MEPS+ have windows, and SWIFT cut-offs differ by currency, so a real adapter returns the cut-off of the rail of each order and the report is filtered by `serviceLevel`. An order sent just before the cut-off may be reported under the next date.

**Unmatched in both directions.**

| Direction | Where | Rule |
|---|---|---|
| Hub-only (D-127) | `data[].submissionSeen = false` | The hub holds an order this ACL never forwarded: a late landing after a timeout, or another channel of the bank. `payments` raises an exception. |
| Ours-only | `oursOnly` on the first page | An order the ACL sent in the date (state `SUBMITTING`, `ACKNOWLEDGED` or `UNCONFIRMED`) that the hub's report does not list. `ROLLS_TO_NEXT_DAY` when sent less than the grace before the cut-off; `IN_FLIGHT` when sent less than the grace before the report was generated; `EXCEPTION` otherwise, and `payments` asks the hub by status query: a `NOT_FOUND` there is an exception to work, not a match. Grace is `acl.payment-hub.report-ours-only-grace`, default 5 minutes. |

Ours-only reads the ACL's own message log (at most 20,000 rows, 500 shown, the full count given). The submission time is the service clock's, so a moved simulator clock and a report agree.

**Snapshots.** They are held in memory, so the report assumes one replica (see the limits in section 4). Two open snapshots per tenant and date, bound per caller, can lock an operator out when an automated job and a manual rerun overlap; the `429` carries `Retry-After`. A real adapter reads the hub's own report, which a replica need not hold.

## 4. Numbers and limits

| Concern | Figure |
|---|---|
| Open quotes | Held in memory per tenant (the quote life is at most 180 seconds, so lapsed quotes are few); lapsed ones are dropped an hour after expiry; at most 10,000 open per tenant, then `503`. At 200 bytes each that is 2 MB. |
| Quote call | One hub call, no database; budget 1 s; the ACL does not retry it. |
| Tracking steps | Three per overseas order; a day's 5,000 overseas orders queue 15,000 tasks in a heap, under 2 MB. |
| Report snapshots | Cap of 2 per tenant and business date; lifetime default 15 minutes, 1 to 30; a snapshot of 5,000 orders is about 1 MB. |

### Known limits of the simulator

These hold for the simulated hub and are not a design for a real adapter.

| Limit | Why it is acceptable | What a real adapter does |
|---|---|---|
| One clock for the whole service (`AdvanceableClock`): a tenant with `simulate` moves every tenant's quotes, expiries and reports. | The control exists only under the `simulator` profile with `control-enabled`, default false; `SimulatorGuard` refuses to start otherwise. No bank values file may set `ACL_SIMULATOR_CONTROL_ENABLED`; the guard test covers the `simulate` scope. | The system clock, offset zero. |
| Quotes, report snapshots and cursors are in memory. With more than one replica a cursor or quote on another pod answers `410` or `FX_QUOTE_UNKNOWN`. | Single replica in the demo. | Quotes live in the hub (the rate and the deal are the hub's); the ACL keeps no quote or snapshot in memory, or keeps them in shared encrypted storage. |
| The quote store forgets on restart. | Quotes live at most 180 seconds. | As above. |

## 5. Decisions needed

The fee amounts remain Luong's decision (D-134); nothing here sets them. Rate and fee tables, the quote life, the corridor caps, the visible tracking steps, the rounding mode, the ours-only grace and the snapshot lifetime are properties with the defaults above. Decision needed from the bank for a real adapter: the rounding mode (against the customer or half up) and the corridor limits, which are the bank's and the scheme's.

**First item for the M5 build (not in this change).** The Keycloak realm has only `payments-operator`. D-124 (claim by makers only, checkers read and release a lapsed lease) and D-128 (a viewer exports masked evidence, unmasked needs a checker) need roles `payments-maker`, `payments-checker`, `payments-viewer` with scopes for claim, approve and export, **enforced in the `payments` API on the server**. They belong to the `payments` OpenAPI and the realm export, which this change does not touch; the hub contract here has no user roles, only the service scopes `read`, `write` and `simulate`.
