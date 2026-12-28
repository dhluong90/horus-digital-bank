# Bills, pay later and direct debit

Satish pays a utility or the bank's own card or loan as a biller, dates a bill or a payment to an account for later or repeats it, and approves or cancels a GIRO direct debit. API: [payments openapi](../../../services/payments/api/openapi.yaml), [payments-bff openapi](../../../experience/payments-bff/api/openapi.yaml).

## What it does

- **Bills.** `GET /api/v1/billers` lists the bank's billers and the processor's. A reference is checked for format, and by check digit where the biller says so, before anything is sent. A wrong reference is refused in plain words. The reference is stored sealed (AES-256-GCM) and deleted when the order ends. The hub sees the masked reference only for the bank's own card or loan.
- **Scheduled payments.** A payment dated later is stored `SCHEDULED` (the app reads it as `PENDING` with `scheduledFor`). A date on a weekend or holiday moves to the next working day. A payment that needs a code (new payee, or a large amount) asks for it when it is made, not on its day; without the code it ends and nothing is sent. On the day, the limits and the scam and screening checks run again, so a payment is refused if a limit was lowered in between. A kill switch, freeze or operator block set in between stops a payment the customer confirmed when it was made: it is not sent, and the customer is told so without the reason. A payment that needed no code is still sent ([#653](https://github.com/dhluong90/horus-digital-bank/issues/653), [what a stop does not reach](controls.md#stop-a-payment-type-or-one-customer)). The customer cancels it before its day.
- **Repeating payments.** A plan creates a standing instruction and a first order. One code, asked for when the plan is made, covers the whole plan (D-122); without it the plan stops. The customer skips the next one, lowers the amount, or stops the plan. This holds for the first payment too while it waits for its day (#740): a stop or a skip cancels it, and a new amount is the one that is sent. A payment that has started goes on, and the answer says so (no `cancelledOccurrence`). The list of plans carries the first payment; the list of scheduled payments leaves it out. A plan that ends before its first payment is refused. Raising the amount needs step-up. Amending anything else means a new plan.
- **What can be scheduled.** In the app, bills and payments to an account number: a later day, or every week, month or year. PayNow and own-account transfers cannot be scheduled in the app yet. The API allows more: a repeating own-account transfer, and one later day (no repeat) for PayNow. An overseas payment cannot be scheduled.
- **GIRO with eDDA.** A biller's direct-debit request reaches the customer. The customer approves with step-up, lowers the limit freely, raises it with step-up, or cancels. A debit under a mandate shows under that direct debit and alerts the customer; after a cancel the next debit is refused.

```mermaid
stateDiagram-v2
  direction LR
  [*] --> SCHEDULED: dated later
  SCHEDULED --> PENDING_AUTH: code needed, asked at once
  PENDING_AUTH --> SCHEDULED: customer confirms
  PENDING_AUTH --> EXPIRED: not confirmed in time
  SCHEDULED --> INITIATED: day arrives, limits and scam checks run again
  SCHEDULED --> CANCELLED: customer cancels
  INITIATED --> REJECTED: a check fails, such as a lowered cap
  INITIATED --> SENT: submitted once to the hub
  SENT --> SETTLED
```

## Configure it

| Setting | Default | Effect |
|---|---|---|
| `payments.v2.payment-types.<TYPE>.schedule` | `NONE` | `NONE`, `ONE_OFF` or `RECURRING` per type; otherwise `422 SCHEDULE_NOT_ALLOWED` |
| `PAYMENTS_SCHEDULING_WEEKEND`, `PAYMENTS_SCHEDULING_HOLIDAYS` | Sat, Sun; sample dates | Working-day calendar (D-111) |
| `PAYMENTS_SCHEDULING_MAX_DAYS_AHEAD` | `366` | Later dates answer `422 EXECUTION_DATE_TOO_FAR` |
| `PAYMENTS_SCHEDULING_CATCH_UP_DAYS` | `3` | After an outage, an occurrence this overdue still runs, flagged `late`; older ones are missed and the customer is told |
| `PAYMENTS_SCHEDULING_ACTIVATION_INTERVAL` | `PT30S` | How often scheduled orders are activated |
| `PAYMENTS_BILL_REFERENCE_KEY` | none, required | At least 32 characters, from the vault. Changing it makes sealed references of orders in flight unreadable |
| `payments.billers.processor-directory` | `true` | `false` for a bank with no processor |
| `PAYMENTS_MANDATES_APPROVE_ACTION`, `_RAISE_LIMIT_ACTION`, `_CANCEL_ACTION` | `MANDATE_APPROVE`, `MANDATE_LIMIT_RAISE`, `MANDATE_CANCEL` | The iam step-up actions |
| `PAYMENTS_MANDATES_RECENT_DEBITS` | `3` | Latest debits shown under each direct debit (1 to 10) |
| `ACL_SIMULATOR_MANDATES_BANK_MAX_LIFETIME` | `P7D` | How long a direct-debit request waits (`giro.eddaRequestMaxDays`, D-121) |

## Run it

`tools/demo-m3.sh` runs 40 checks in eleven groups: two bills, a wrong reference, a Saturday date, a refusal on the day, a cancel, a repeating plan whose second payment is sent on its day by itself, the lists, and the direct-debit steps.

Output of the last lines on a clean stack, 31 of 31 checks:

```
== 0. Sign in
PASS: 1 Satish is signed in through the edge
== 1 and 2. Pay a biller (#310)
PASS: 2 a SINGTEL bill with a valid reference is paid
PASS: 3 the bank's own card is paid as a biller
== 3. A wrong reference is refused before it is sent (#310)
...
PASS: 29 the debit alert reaches the notification adapter
PASS: 30 the customer cancels the mandate
PASS: 31 a later debit is refused
== 31 checks: 31 PASS, 0 FAIL
RESULT: PASS
```

## Limits

- The holiday calendar is one list for the whole service. A list per tenant is not built.
- The payments service runs on the system clock, not the hub simulator's clock. The demo moves an order's date to yesterday in the database to show "the day arrives". Never do this outside the demo.
- A repeat after `PAYMENTS_SCHEDULING_CALENDAR_THROUGH` (2027-12-31) logs a warning; extend the holiday list first.
- eDDA mandate ids from the hub are unique per tenant for the life of the hub and never reused, so a consumer may key its own records on them (stated in `payment-hub-acl.yaml`).
- An account freeze suspends mandates through `POST /hub/v1/mandates:apply-account-state`. In the demo the simulator control API is the only caller. The operations caller is an unscheduled follow-up from An's review on #509.
- A mandate approved on a frozen account starts suspended. More than 50 mandates in one call is refused whole.
- Customer alerts for a direct debit taken, refused or ended are delivered by `payment-process` (see [Status and after payment](status-and-after-payment.md#alerts)).
