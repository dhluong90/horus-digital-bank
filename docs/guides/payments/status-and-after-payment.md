# Status and after payment

Satish always knows where his money is. He is told in plain words when a payment waits, asks for a settled payment back, sees a return, is alerted to money received, and reads receipts and activity. API: [payments openapi](../../../services/payments/api/openapi.yaml), [payments-bff openapi](../../../experience/payments-bff/api/openapi.yaml).

## What it does

- **Status.** When the hub holds a payment pending, the customer reads "Pending" and is told not to pay again. When the hub does not answer, the process queries it. It never submits twice.
- **Recall.** For a settled payment within 30 days the customer picks a reason (`MISTAKE`, `WRONG_AMOUNT`, `OTHER`). An operator approves or rejects it. The recall goes to the hub once the approval commits. A step-up applies by the payment rule (D-139).
- **Returns.** A hub return is applied to the order once, by hub reference. The order becomes `RETURNED`, one `RETURN` entry is booked next to the debit, and the customer gets the alert `PAYMENT_RETURNED`.
- **Alerts.** Money received (`CREDIT_RECEIVED`, sender name masked) and returns, once per hub reference. A credit to an unknown account alerts nobody.
- **Alerts about plans, limits and Money Lock.** One alert for each: a payment of a repeating plan that was never made (`PLAN_PAYMENT_MISSED`) or did not go through on its day (`PLAN_PAYMENT_FAILED`), a raised limit that starts (`LIMIT_RAISED`), locked money that is free again (`MONEY_LOCK_RELEASED`). They show in the alerts list and open the screen they are about. A plan that is stopped (`PLAN_STOPPED`), one payment of it that is skipped (`PLAN_PAYMENT_SKIPPED`) and a scheduled payment that is cancelled (`SCHEDULED_PAYMENT_CANCELLED`) raise one alert each, so a customer also learns of a change that was not theirs. When nobody confirmed the first payment of a plan by its day, the alert of that payment also says that the plan was not set up. When the first payment ends unconfirmed earlier, or the plan starts the same day, one alert of its own says it (`PLAN_NOT_SET_UP`).
- **Alerts the customer can act on.** A higher limit (`LIMIT_RAISE_REQUESTED`) or an unlock (`MONEY_LOCK_UNLOCK_REQUESTED`) that was asked for and can still be cancelled, a new direct debit request with its last day (`MANDATE_REQUESTED`), and a payment that we could not get back (`RECALL_REFUSED`, no reason given).
- **Receipt and activity.** Read from the core on each call and never copied. A core that cannot answer gives `503 CORE_UNAVAILABLE`.

```mermaid
stateDiagram-v2
  direction LR
  [*] --> REQUESTED: customer asks
  REQUESTED --> APPROVED: operator approves
  REQUESTED --> REJECTED: operator rejects
  APPROVED --> SENT: hub took it
  APPROVED --> REFUSED: hub refused at intake
  SENT --> ACCEPTED: hub accepts, money returns
  SENT --> REFUSED: hub refuses
```

## Configure it

| Setting | Default | Effect |
|---|---|---|
| `PAYMENTS_RECALL_ENABLED` | `true` | `features.recalls`. Off answers `422 RECALL_NOT_ALLOWED` for new requests |
| `payments.recall.window-days` | `30` | Days after settlement a recall may be asked for |
| `payments.recall.max-per-day` | `3` | Cases one customer may open per business day |
| `payments.recall.step-up-action` | `RECALL_REQUEST` | iam action for the step-up |
| `payments.recall.send-retry.max-age` | `PT24H` | After this, an unsent approved case is marked stuck and `payments.recall.stuck.v1` is published |
| `payments.activity.page-size`, `.lookback-months` | `20`, `12` | Activity paging and look-back |
| `payment-process.alert-notify.kinds.<KIND>.{enabled,channel,template,text}` | see `application.yml` | Which alert kinds are sent, on which channel, with which general text |
| `ALERT_EVENTS_GROUP_ID` | `payment-process-alerts` | Consumer group of the alert notifier; needs `ORDER_EVENTS_CONSUMER_ENABLED=true` |

<a id="alerts"></a>
### Messages to the phone and by email

`payment-process` delivers them. It reads `payments.alert.raised.v1`, sends each alert once (marker table `prc_alert_notice`, keyed by tenant and event id) through `customer` to the notification adapter, with the channel, template and general text set per kind. The text has no amount and no name and says which screen to open, because others can read a phone or a mailbox (D-162). The service does not start when a kind that is sent has no text. A kind that is not listed, or has `enabled: false`, is not sent.

For `PLAN_STOPPED`, `PLAN_PAYMENT_SKIPPED` and `SCHEDULED_PAYMENT_CANCELLED`, keep email or SMS next to push, so that the customer is also told outside the app.

A send that fails on an outage, a 5xx or a timeout is retried on `retry-backoffs`. A malformed event, a tenant id outside `[A-Za-z0-9_-]{1,64}`, a 4xx refusal or exhausted retries is parked in `prc_alert_dead_letter` (reason, no payload) and counted in `payment.alert_notify.dead{reason}`. There is no replay tool for parked rows yet, and no purge job for the two tables. Watch the counter.

## Run it

`tools/demo-m4.sh` runs eighteen checks: pending, settle, recall, approve, return, alert, receipt, an inbound credit and its phone message, a duplicate hub message, a credit to an unknown account, and a missing recall-queue parameter.

Output from before the phone message was checked, on a stack after `make demo-up`, 17 of 17 checks:

```
== 0. Sign in
PASS: 1 Satish is signed in through the edge
== 1 and 2. Pending at the hub, then sent
PASS: 2 the hub is in a stand-in window for instant payments
PASS: 3 the receipt says the receiving bank has not confirmed it and not to pay again
PASS: 4 the window closes and releases the held payment
...
== 11. The operator recall queue needs its status
PASS: 17 the queue without status answers 400 VALIDATION_FAILED, not 500
== 17 checks: 17 PASS, 0 FAIL
RESULT: PASS
```

## Limits

- The recall request alert is stored and published but is not in `GET /api/v1/payment-alerts`; adding it to that response is a breaking contract change.
- A recall the hub refuses is not shown in the demo: the hub script is keyed by the payment id, which is not known before the payment is sent.
- Customers are never told that a rule, a score or a screen ran. Alert wording never mentions scam, fraud or risk.
