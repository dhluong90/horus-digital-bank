# Release notes: payments M1 to M7

What a Singapore retail customer and a bank operator can now do, and what to watch. Each line names its pull request. Details are in the [payments guide](../guides/payments/README.md).

## Pay anyone (M1)

- **Pay another bank in Singapore.** Satish pays an account number and bank code; the hub chooses FAST or MEPS+. PR #377. [Guide](../guides/payments/pay-anyone.md).
- **Pay a PayNow proxy.** He sees the registered name, masked, and confirms before money moves. PRs #412, #419.
- **Scan an SGQR or PayNow QR.** The amount and reference the QR fixes are enforced. PR #429.
- **Payees and PayNow ID.** Add, rename and delete payees with step-up; register or remove his own proxy. PRs #425, #421.

## Controls (M2)

- **Limits that hold.** Two operators set a bank cap; a customer can only lower it, and raises wait 24 hours. PRs #481, #484. [Guide](../guides/payments/controls.md).
- **Step-up by rule.** "Confirm it's you" for every payment to a new payee, whatever the amount, and for a large amount; single use. A payee that is not saved is new each time (D-165). PRs #473, #410.
- **Scam protection.** Repeat-payment warning, new-device cooling-off, scam score with call-back hold. PRs #482, #483, #486.
- **Kill switch, block and screening.** Two operators switch off a type or a customer; true hits are blocked. Switches saved before #650 start to work after the update, and a bank with its own operator tool must read the new block field `orderPaymentType`: [read this first](../guides/payments/controls.md#stop-a-payment-type-or-one-customer). PRs #487, #652.
- **Block one customer by number.** A maker sees the masked name first; only a checker approves or lifts the block. Without approval it ends after 24 hours. Refused from now on: a block without a customer number, one for longer than the bank's limit, and one with two end times. [Before you update](../guides/payments/controls.md). API only for now. Issue #666. [How](../guides/payments/controls.md#stop-a-payment-type-or-one-customer).
- **Money Lock.** The customer locks funds as a lien in the core; unlock needs step-up and a wait. PR #470.

## Bills and pay later (M3)

- **Pay a biller,** including the bank's own card or loan; a wrong reference is refused before sending. PR #510. [Guide](../guides/payments/bills-and-pay-later.md).
- **Schedule and repeat.** Limits and scam checks run again on the day; a lowered cap refuses the payment. In the app, for bills and payments to an account. PayNow and own-account transfers cannot be scheduled in the app yet. PRs #512, #520.
- **GIRO with eDDA.** The customer approves, limits or cancels a direct debit. PR #509.

## Status and after payment (M4)

- **Always told.** Pending, returned and received are shown in plain words, with alerts. PRs #514, #516. [Guide](../guides/payments/status-and-after-payment.md).
- **Recall, receipt and activity.** Ask for a settled payment back; read receipts and history from the core. PRs #514, #520.
- **Answer a request for money back.** The operator's case now has the amount, masked payee and payment date. API only for now. Issue #683.
- **Alerts for recall, repair and mandate events** reach the customer through `payment-process`. PRs #540, #541.

## Operations (M5)

- **Repair with four eyes.** An unknown payment is resolved by a second person on hub evidence; nothing is resubmitted. PRs #523, #526. [Guide](../guides/payments/operations.md).
- **Trace and match.** Every step with rule versions, and the day's orders matched to the hub. PRs #523, #527.

## Overseas (M6)

- **Firm rate before confirm,** with fees for each way of paying them. PRs #519, #522. [Guide](../guides/payments/overseas.md).
- **PayNow cross-border and SWIFT** with a corridor cap, purpose and masked beneficiary, signed against a keyed digest. PRs #525, #528, #530, #532.
- **Tracking** in four customer steps; the hub clock is movable in the demo. PR #519.

## Acceptance (M7)

- **Add a payment type with no code.** A PayNow type is a profile line and four settings. PR #534. [How-to](../how-to/add-a-payment-type.md).
- **Demo scripts** for M3 to M5 and `make demo-up`. PR #533. The iam step-up limit fix is PR #539.

## Changes you must act on

- **`PayType` is a string, not an enum, in the payments-bff contract** (PR #534). Regenerate every client generated from the payments-bff or payments contract.

- **Bills have their own limit** (#641). Deploy `payments` first, then publish the new `pay-limits` and `pay-account-validation` rule sets; never the other way round. [Steps](../guides/payments/controls.md).
  - A bill moves from the S$3,000 a day it shared with own transfers to S$10,000 a day and a payment in the app. Decide the figure before you publish (#647).
  - Bank caps stored as `SG_BILL`, `SG_FAST_ACCOUNT` or `SG_INTERNAL_OWN` start to apply. Check the caps in force before the update.
  - Transfers to another customer get their own S$3,000 a day and no longer share it with own transfers.
  - Payments answers with the limit's own name: send `SG_BILL`, read `BILL_PAYMENT`. A bank cap on an unknown type is now `422`.

- **Viewers could approve** limits, switches and blocks, and decide held payments and recalls (#665). A bank with its own realm must change it there itself, in the order given, or every operator is locked out. [Steps](../guides/payments/operations.md).
- **Viewers no longer read repair and money cases**; the API answers `403` (D-158). Someone who needs them gets the maker or the checker role. A viewer keeps Search, the trace and Match, with "note recorded" in place of a colleague's note. A masked evidence file says the same. Every evidence file is marked as internal to the bank.

- **A payment held for a check now finishes** (#674). Update `payments` before `payment-process`; an older `payments` does not know the step that ends an undecided hold. [Details](../../process/payment-process/README.md).
  - With no decision, the payment ends as refused after `heldPayment.expiryHours` of the bank profile, 24 hours by default.
  - Payments started before the update do not get this. If one is held, it can only be refused, never let go.
- **Payments held for a check** (#676). Update `payments` before `payment-process`; otherwise a retried hold can answer `422 IDEMPOTENCY_KEY_REUSE_MISMATCH`. Finish the rollout on every replica before you rely on the decision by two people: older replicas still use the earlier rule. [Details](../../services/payments/README.md).
- **A released payment waits for its customer** (#716, D-155). The app lists it, and the customer has two hours to confirm it instead of five minutes (`releasedPayment.confirmMinutes` of the bank profile). Install in this order: all `payments` replicas; `payments-bff`; then `payment-process`, old replicas stopped before the new ones start. A payment held or waiting before the update keeps five minutes. [Details](../../process/payment-process/README.md).
  - The wait never outlives the accepted rate of an overseas payment; such a payment ends unsent and is started again.
  - Payments already waiting at the update keep the earlier time.
  - Keep the new-device cooling-off (`NEW_DEVICE_COOLING_OFF_ENABLED`) off until the customer's token carries the `device_id` claim. With it on and no claim, no payment can be confirmed.
- **A code for every new payee** (#762, D-165). Install in this order: all `payment-process` replicas, publish the new `pay-step-up` rule set, then `payments`, `payments-bff` and the app. In any other order a payment to a payee that is not saved can end unsent with `CONTROL_OUTCOME_MISSING`.
  - The updates for later payments of a plan (#732, #740), for alerts (#741, #759, #771) and for the payee's full name (#744) need `payments` before `payment-process`. Install them completely first, with a version that does not have #762 yet, and then this one. Do not install both in one step.
  - A payment to a payee that is not saved, started before the update and authorised after it, ends unsent; the customer starts it again.
  - The same happens on its day to a payment with a later date, or the first payment of a plan, that already waits for that date. Before the update, list the orders in status `SCHEDULED`, and ask the customers who pay a payee that is not saved, or was never paid, to cancel the payment and make it again after the update.
  - `payments` now reads the owner of both accounts of an own transfer from the core when it authorises; with the core down the call answers `503 CORE_UNAVAILABLE` and is repeated.
- **A released PayNow payment gets a fresh name check** (#701, D-156). Just before sending, `payments` looks the payee up again and sends only when it is the same person at the same bank; otherwise the payment ends unsent with the text of the name check. A QR payment keeps the end of its check. The installation order is the one above; update every `payments` replica before the bank lets PayNow payments go on; hub adapters must meet hub contract 1.5.0, where a `lookupId` pays the account it was resolved to. [Details](../../services/payments/README.md#paying-a-paynow-proxy)

## Known limits

- **Account freeze.** It reaches the hub only in the demo, through the simulator control API, until the operations caller is built as an unscheduled follow-up from An's review on #509. (PR #509)
- **eDDA mandate ids** from the hub are never reused; the contract states it, so you may key records on them. (PR #509)
- **Parked alerts.** Alerts for recall, repair and mandate events are delivered by `payment-process`. A failed one is parked in `prc_alert_dead_letter`; there is no replay tool and no purge job yet. (PR #541)
- **Contract exceptions.** The product owner granted two: D-142 (`svc:payments.trace-write` on the rule-decision route, PR #535) and D-143 (`POST /hub/v1/mandates:apply-account-state`, PR #509). Both are removed with #411.
- **Demo stack.** The iam step-up limit is 500 challenges per window and is for a laptop only; the service default is 10 per 15 minutes. (PR #539)
- **`demo-m6` needs a fresh stack.** It moves the hub clock and it never goes back. Run `make demo-reset` before it and before any script after it.
- **Placeholders.** Corridor caps and fees are demo values, not bank prices (D-134).

## Upgrade note: PayNow kinds of a payment type (#695)

- A payment type takes a PayNow payee only if `payments.v2.payment-types.<type>.proxy-methods` lists its kind (`PAYNOW_MOBILE`, `PAYNOW_NRIC`, `PAYNOW_UEN`, `SGQR`). A type without the setting takes none; an empty list stops the service from starting.
- Before upgrading, a bank that added its own PayNow type must set `proxy-methods` on it, the same as the `methods` in its profile. Otherwise its PayNow payments are refused with `422 PROXY_KIND_NOT_ALLOWED`.
- A recorded (record-mode) lookup stores no kind, so it is now refused for every type.
- Dated payments made before the upgrade are not checked again when they fall due.

## Upgrade note: scoring every payee kind (#717)

- Install `payments` before `payment-process`. The older `payments` has no `GET /api/v1/proxy-lookups/{lookupId}/payee`; until it is there a PayNow or QR payment waits at the scoring step and is retried, and nothing is sent.
- A bank's own fraud adapter must accept the payee schemes `MOBILE`, `NRIC`, `UEN`, `BILLER` and `OVERSEAS` before the update, and must not keep a refused request under its idempotency key. The fraud adapter contract is 0.2.0 and the payments contract 0.38.0, both additive.
- A payment to a PayNow proxy is scored only from a confirmed name check of the same customer; a lookup that is unknown, not confirmed or of another customer keeps the step failing.
- Migration V57 adds the column `kind` to the read audit (`REGISTERED_NAME` for older rows, `PAYEE` for a read of the proxy).

## Upgrade note: later payments of a repeating plan (#732, #740)

- Later payments of repeating plans did not start before this version. Now they do. Install in this order: all `payments` replicas (0.47.0), `payments-bff`, then `payment-process`. It also holds when #716, #701 and #717 are already installed, and goes before the order in the note on alerts (#741) if you install both together; that note says what happens to an alert raised in between.
- **The first sweep, about a minute after `payment-process` starts, takes up the starts that failed before.** It pays the ones due in the last 3 days (`PAYMENTS_SCHEDULING_CATCH_UP_DAYS`) and tells the customer about each older one, one message for each payment.
- Look at the list before you install, in the database of `payment-process`: `SELECT tenant_id, party_id, instruction_id, occurrence, claimed_at FROM prc_occurrence_start WHERE payment_id IS NULL AND party_id IS NOT NULL ORDER BY claimed_at;` Warn your service desk if it is long.
- A payment made for a later date asks for the customer's code at once, not on its day. A switch, freeze or block set before its day then stops it, and the customer is told; one that needed no code is still sent (#653). Payments that already wait keep the old way.
- Until the first payment of a plan starts, the plan shows it as the next payment. Skip, stop and a new amount now hold for it too. A first payment that already waits when you install is sent with the new amount, but its limit is counted for the amount it was made with.

## Upgrade note: alerts about plans, limits and Money Lock (#741)

- If #716, #701 or #717 is not installed yet, keep their order: all `payments` replicas, `payments-bff`, then `payment-process`. Keep the time between them short: an alert of the new kinds raised in between is in the alerts list, but no message is sent for it. If they are already installed, install `payment-process` before `payments`.
- Replace all copies of `payments` without a long pause. An older copy cannot read the new alerts, so the alerts list fails for a customer who has one, during the update and after a rollback. Payments are not affected.
- Only changes after the upgrade raise an alert.
- Alerts write Singapore dollars as `S$`. Alerts stored before the upgrade keep `SGD`.

## Upgrade note: more customer alerts (#759)

- Install in the order given for #741. An older `payment-process` does not send the new alerts and does not come back to them.
- Every message that leaves the app now has a general text. A bank that added an alert kind of its own under `payment-process.alert-notify.kinds` must give it a `text`, or the service does not start.
- A bank with its own notification adapter: `amount` and `payeeNameMasked` are now empty in every message, also in the one about the result of a payment. The adapter gets these templates for the first time: `PAYMENT_RECEIVED`, `PAYMENT_RETURNED` (as an alert), `PAYMENT_RECALL_REFUSED`, `MANDATE_REQUESTED`, `LIMIT_RAISE_REQUESTED`, `MONEY_LOCK_UNLOCK_REQUESTED`. Teach it these names before the update: an alert that the adapter refuses with a 4xx is not sent, and it is not sent again later.
- Money received and money returned are now sent to the phone. To keep them in the app only, set `enabled: false` for `CREDIT_RECEIVED` and `PAYMENT_RETURNED`.
- From this version the alerts list leaves out a kind it does not know. After a rollback to an older version it fails for a customer who has a new alert, as described for #741.

## Upgrade note: alerts on a stop, a skip and a cancel (#771)

- Install in the order given for #741. An older `payment-process` does not send these alerts and does not come back to them.
- A bank can change the channel and the words of these alerts, not switch them off: `payment-process` does not start with `enabled: false` for `PLAN_STOPPED`, `PLAN_PAYMENT_SKIPPED` or `SCHEDULED_PAYMENT_CANCELLED`.
- A bank with its own notification adapter gets these three names as new templates. Teach it the names before the update.

## Upgrade note: a repeating payment that was not set up (#774)

- A plan whose first payment nobody confirmed raises `PLAN_NOT_SET_UP` in the alerts list. The phone gets nothing extra. Only plans that end after the upgrade raise it.
- An older app shows the title and text of the alert. After a rollback of `payments` the alerts list leaves it out.

## Upgrade note: payments that were not sent stay in Activity (#752)

- The customer finds the payment at its place by time, as "Not sent", with its amount and no minus.
- Install all `payments` replicas, then `payments-bff`, then the app. With #741 in the same update, keep the order given there; the app comes last.
- Replace all copies of `payments` without a long pause. An older copy does not know the new page cursor, so "Show earlier" can fail during the update and after a rollback. Opening Activity again helps. Payments are not affected.
- Payments that the customer cancelled or declined are left out. `payments.activity.not-confirmed-reasons` sets which reasons count as that. A repeat warning that nobody answered in time (`DUPLICATE_NOT_CONFIRMED`) is shown as "Not sent". [Settings](../../services/payments/README.md).

## Upgrade note: the payee's full name (#744)

- Install in this order:
  1. The bank profile: set `ownBankCodes`, now required, and pass it to `payments` and `payment-process` as `PAYMENTS_ON_US_BANK_CODES`, the same value for both.
  2. `payments` 0.57.0, every replica. Migration V61 adds one table and two columns that may be empty; an older replica keeps working beside it.
  3. `payments-bff` 0.34.0, every replica.
  4. `payment-process` 0.20.0. In front of an older `payments` it answers `503 NAME_CHECK_UNAVAILABLE` to every payment by account number to this bank: nothing is sent, and the customer can try again.
- With #741 in the same update, this order counts: `payments` before `payment-process`. Keep the time between them short, for the reason given there.

## Daily match with the hub (#734)

- The match of our orders with the hub's report now runs by itself each morning for the day before: `PAYMENTS_OPS_MATCHSCHEDULE_TIME` (default `06:00` in `PAYMENTS_BUSINESS_ZONE`), `_ENABLED` to switch it off. It catches up at most 3 days after downtime, never before the timer first saw the bank, and tries again every 15 minutes for 2 hours when the hub's report is missing or not closed. A day it gave up on shows on the match page as "did not run" until someone matches it. The run is started by the system. Payments contract 0.41.0 (additive), migration V60.
- To confirm with each bank before a pilot: the hub's report for a day is ready by the set time. Set the time later if it is not.

## PayNow payments abroad arrive (#787)

- A PayNow payment abroad was never sent: it stayed "Sending" after the code, with nothing booked. The bank now confirms the name check for it, as it does for a PayNow payment at home, and it goes out.
- If the name check ran out, or the payee behind the PayNow link changed, the payment ends as not sent (`FAILED`, `PROXY_LOOKUP_EXPIRED`) and its limit and any money set aside are given back.
- Install `payments` 0.58.1, then `payment-process` 0.20.1. No migration. A payment that got stuck before the update is not sent by it; it still has to be closed by hand.
