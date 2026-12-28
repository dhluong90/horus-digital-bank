# Controls: limits and scam protection

Limits, confirmations and holds that stop a bad payment before money leaves. When a scheduled payment falls due, the limits and the scam and screening checks run again. The kill switch and the operator block are asked again only for one the customer confirmed when it was made. API: [payments openapi](../../../services/payments/api/openapi.yaml).

## What it does

| Control | Who acts | Result |
|---|---|---|
| Bank cap per payment type and channel | Two operators (maker-checker) | Lowers the limit the rule set gives; the stricter of the channel cap and the `ALL` cap wins |
| Customer's own lower limit | Customer | A lower value applies at once. A raise needs step-up and waits 24 hours; the old limit holds meanwhile |
| Step-up or signing | Rule set `pay-step-up` | "Confirm it's you" for every payment to a new payee, whatever the amount, and for a large amount. A payee is known when it is saved and has already had a confirmed payment; the order is signed with the single-use token |
| New-device cooling-off | Profile switch | A new device gets a lower new-payee cap and step-up for a period |
| Repeat-payment warning | Rule set `pay-duplicate-check` | Same payee, amount and type from the same account inside the window: the customer confirms or declines. Not asked on the day of a payment approved ahead (D-122) |
| Scam score and call-back hold | Rule set, then an operator | The payment is held; an operator releases it or it is cancelled at expiry. The customer is never told why |
| Kill switch and operator block | Two operators | A payment type, or one customer, is refused with a plain message |
| Screening | Rule set | A true hit blocks; a possible hit waits for review |
| Money Lock | Customer | Locks an amount of the customer's own account as a lien in the core. Unlock needs step-up and a 48-hour wait |

## Configure it

| Setting | Default | Effect |
|---|---|---|
| `PAYMENTS_CUSTOMER_LIMITS_ENABLED` | `false` | `features.customerLimits` of the profile. Off answers `404 FEATURE_NOT_ENABLED` |
| `PAYMENTS_CUSTOMER_LIMITS_TYPES` | `SG_P2P,SG_FAMILY_ALLOWANCE,SG_FAST,BILL_PAYMENT` | Types a customer may set a limit for |
| `payments.limit-type-aliases` | `SG_BILL: BILL_PAYMENT` and two more | Other names of a limit. A bill is `SG_BILL` in an order and counts under `BILL_PAYMENT` |
| `payments.limit-types` | the nine limit types of `pay-limits` | A bank cap on any other name is refused with `422` |
| `PAYMENTS_BLOCK_LAPSE` | `PT24H` | How long an operator block runs without approval, and the longest one may ask for; at most `PT72H` |
| `PAYMENTS_CUSTOMER_LIMITS_RAISE_WAIT` | `PT24H` | Wait between a confirmed raise and the day it counts |
| `payments.step-up-rule.cooling-off-enabled` | `false` in code, on in every bank profile (D-140) | Needs the `device_id` claim on the token; with it on and no claim, the rule fails closed |
| `payments.step-up-rule.cooling-off-hours` | `12` | Length of the cooling-off |
| `PAYMENTS_MONEY_LOCK_ENABLED` | `false` | `features.moneyLock`. Off answers `404 FEATURE_NOT_ENABLED` |
| `PAYMENTS_MONEY_LOCK_UNLOCK_WAIT` | `PT48H` | Wait between a proved unlock request and the release (D-102) |
| `DUPLICATE_CHECK_ENABLED`, `DUPLICATE_ANSWER_TIMEOUT` | on, `PT5M` | Repeat-payment warning and how long the customer has to answer |
| `PAYMENTS_OPERATOR_ROLE`, `PAYMENTS_OPERATOR_CLIENTS` | `payments-operator` | Who counts as an operator session |
| `STEP_UP_MAX_REFUSED` | `3` | Refused tokens before the order expires with `STEP_UP_ATTEMPTS_EXCEEDED` |

How to change a bank cap: an operator proposes it with `POST /api/v1/bank-limit-changes`; a checker approves with `:approve` (`Idempotency-Key` and `If-Match` required). Anyone without the checker role gets `403`; a checker who asked for the change gets `422 FOUR_EYES_REQUIRED`. The same holds for `:reject`. Nothing applies before approval.

Upgrading a running bank to the release with #641 (bills under their own limit), in this order:

1. Stop every older `payments` instance, then start the new release. Migration `V52` moves what bills used today from own transfers to Bills. Caps and own limits stored under another name (`SG_BILL`, `SG_FAST_ACCOUNT`, `SG_INTERNAL_OWN`) keep their figures and apply from then on.
2. When no older instance is left, publish the new `pay-limits` and `pay-account-validation` rule sets (import, request publish, approve by a second person). A deployment does not replace a rule set that exists.

Never publish the rules first. An older release under the new rules finds no cap stored as `SG_BILL` and starts a second daily count at S$10,000: more leaves in a day than before the update.

What holds in between:

- **Between step 1 and step 2** a bill counts under Bills by the type of its order, so its caps, the customer's own limit and the usage of the day hold, and nothing used in between is lost. Its daily limit is still S$3,000, now for bills alone: own transfers have their own S$3,000 from step 1. The amount a refused customer is told they can still send is read from own transfers until step 2. The log warns with `publish the pay-limits rule set of this release` for each such bill.
- **An older instance still running after `V52`** counts bills under own transfers and applies no cap to them, as before the update. That usage is not moved later, so up to S$3,000 more could go to bills that day. If you cannot stop all older instances first, switch `SG_BILL` off with the kill switch before step 1 and on again after it, away from the time scheduled payments run.
- **Transfers to another customer** (`SG_INTERNAL_THIRD_PARTY`) count with own transfers until step 2 and alone, from zero, after it. On that day up to S$3,000 more can be sent, and from then on the two types no longer share one S$3,000.

After step 2 a bill has the bank default of the bill rows (S$10,000 a day and a payment in the app) in place of the S$3,000 it shared with own transfers. Decide that figure before you publish (#647).

A demo stack on an existing volume keeps its old rule sets, because they are seeded once. It behaves as between the two steps until you run `make demo-reset`, which drops all demo data, or publish the rule sets.

What a refused customer sees: the limit that refused, and the most they can send now across the payment type, the bank caps and their own limit (`limit.sendable` on `GET /v1/payments/{paymentId}`). A cap for one payment gives `PER_PAYMENT_LIMIT_EXCEEDED` and never speaks of today; a daily cap gives `LIMIT_EXCEEDED`. If the limits cannot be read, no figure is shown.

### Stop a payment type, or one customer

`POST /api/v1/kill-switch-changes` by one operator, `:approve` by a checker who did not ask for it. A new order of that type then answers `422 PAYMENT_TYPE_SUSPENDED` and nothing is stored. In the back office this is "Limits and switches", "Stop or resume", which offers each type a customer can send once. "Pay Anyone to an account" stops payments to an account at another bank; PayNow has its own switch.

An operator block (`POST /api/v1/payment-blocks`) does the same for one customer, for one type or for all types. It answers `422 PAYMENT_BLOCKED`. It works at once and ends after 24 hours unless a checker approves it; a bank may set up to 72 (`operatorBlocks.lapseHours`). An approved block runs until it is lifted. A block always names one customer; to stop everyone, use the switch. To block one customer, a maker checks the number with `GET /api/v1/payment-blocks/customers/{partyId}` and then posts to the same path with `:block`. Only a checker approves or lifts a block, and a lift needs a reason. The checker who asked may lift it until it is approved; after that another checker must. Nobody approves or lifts a block on their own account, so the operator's token must carry `linked_customer_id` (`NONE` for a person who is no customer).

**In an incident, know what a stop does not reach.** The switch and the block are asked when an order is made. They are asked again, just before sending, only for a payment that was confirmed, held or called back:

| Payment | After a switch or a block |
|---|---|
| New payment | Refused |
| Recurring, second payment onwards | Refused: each one is a new order |
| Scheduled for a later day before the stop, or the first payment of a plan, confirmed with a code when it was made | Not sent on its day. The customer is told, without the reason |
| The same, but it needed no code | **Still sent** on its day |
| Waiting for the customer's signature, a call-back or a review | Not sent, also when it is signed or released |
| Direct debit collected by a biller | **Not stopped.** It makes no order here |

**Operators cannot cancel a scheduled payment yet.** Only the customer can, by cancelling it in the app before its day; the back office has no screen for it. A payment held for a call-back or a review is sent only when it is released, so do not release it. Whether a stop should also hold the scheduled payments that needed no code is an open question ([#653](https://github.com/dhluong90/horus-digital-bank/issues/653)).

**Before you update to the release with #669.** From then on only a checker approves or refuses a bank cap or a payment type switch:

1. **Give the checker role to the people who approve.** The role name is `payments.ops.roles.checker`, shipped as `payments-ops-checker`. An operator without it gets `403`.
2. **Have two checkers if a checker also asks for changes.** Nobody decides their own request.
3. **Requests that still wait stay valid.** A checker decides them.
4. **Change scripts that approve with a maker's token.** They need the token of a checker.

**More than one stop.** A type can be stopped for two reasons at once, for example a fraud case and a maintenance window. `stops` on `GET /api/v1/kill-switches` lists each with its reason and approver, and the approval screen shows them all. Resuming lifts every one, and the audit row and the event name each in `replacedSwitches`. A request to resume lifts only the stops it was asked for: if another stop came in since, approval answers `409 KILL_SWITCH_CHANGED`. Send the request back and ask again. A block is lifted by itself; another block of the same customer stays.

**Before you update to the release with #666.**

1. **Three requests that worked before are now refused with `422 VALIDATION_FAILED`.** `POST /api/v1/payment-blocks` without a customer number, a block for longer than the bank's limit (24 hours, or up to 72 as you set it), and a block with both `expiresAt` and `lapseAfterSeconds`. Use the switch to stop everyone. Change your own operator tool before you update.
2. **Blocks you have keep their end time.** You can read, approve and lift them as before, also one without a customer.
3. **Give every checker the claim `linked_customer_id`** (`NONE` for a person who is no customer). Without it, approving and lifting answer `403 FOUR_EYES_IDENTITY_UNKNOWN`.
4. **Finish the rollout before you rely on the new rules.** Until the last old replica is gone, it still applies the old ones, and a repeated request that reaches the other version can answer `422`.

**Before you update to the release with #650.** The form saved "Pay Anyone" as `SG_FAST` while the app sends `SG_FAST_ACCOUNT`, so the switch stopped nothing. An operator block on such a name had the same fault. After the update:

1. **A switch or block saved then starts to work at once.** Read `GET /api/v1/kill-switches` and `GET /api/v1/payment-blocks` before you update, and lift what you no longer want.
2. **A request to resume that is still waiting cannot be approved** while the type is stopped, because it does not say which stops it lifts. Send it back and ask again.
3. A waiting request to stop a type no order uses is refused with `422 PAYMENT_TYPE_UNKNOWN`. Reject it.
4. **If you have your own operator tool, change it to read `orderPaymentType` on a block.** `paymentType` is left out for a type its closed list has no name for: `SG_FAMILY_ALLOWANCE`, `SG_XB_PAYNOW` and `SG_SWIFT_OUT`. A tool that reads only `paymentType` shows such a block as one on every type, so an operator could think the customer is fully blocked. Only a block with both fields missing covers every type. The back office here already reads the new field.

## Run it

`tools/demo-m2.sh` runs 55 checks in seven groups (warning, bank caps, customer limits, call-back hold, screening, kill switch, cooling-off). It brings the stack down with `docker compose down -v` and builds a fresh one, so it takes several minutes.

The run on 22 Dec 2026 ended with 54 passes and 1 failure. The failing check asserts that the operator token carries exactly one role, `payments-operator`. Since M5 the realm gives `op-maker` the role `payments-ops-maker` as well, so the assertion is out of date. No payment behaviour failed. Output, failing line and result:

```
FAIL: operator token carries the role payments-operator
== Result: 54 PASS, 1 FAIL
exit 1
```

## Limits

- Where no bank cap exists for a type, a first customer limit is accepted as a lowering. The lowest-of rule keeps it harmless.
- Money Lock: one active lock per account. The branch and call-centre unlock is not built (#466).
- If the control tables cannot be read, payments fails closed with `503 PAYMENT_CONTROLS_UNAVAILABLE`.
- `payment-process` and `payments` both ask for the signature on a payment to a new payee. Below the signature floor of a known payee, step-up for a scam signal is decided by the rule set in `payment-process`.
- A raise of a customer limit during the new-device cooling-off is not blocked yet.
