# Operations: repair, trace and match

A back-office user finds any payment, sees every step and the rule versions that decided it, repairs an unknown payment with a second person's approval, and matches the day's orders to the hub. API: [payments openapi](../../../services/payments/api/openapi.yaml). The screens are in `channels/back-office-web`.

## What it does

- **Repair queue.** An order that becomes `UNKNOWN` opens a case. A maker claims it (a 15-minute lease), asks the hub for its status and prepares one action. A checker, a different person, approves or rejects. The hub's answer is the evidence: a maker cannot type "settled". Repair never resubmits to the hub.
- **Trace.** Search by party, reference, amount, date or status. The trace joins process steps, rule decisions (rule set and version), hub steps and audit rows in time order. Names are masked. A viewer and a masked file read "note recorded" where a colleague wrote a note; a maker and a checker read the note on the screen, and an unmasked file carries it (D-158). Two exceptions: a request for money back reads "note recorded" in every file, and a decision on a held payment has no reason in it. Rule steps show stage, rule set and version. Every file says at its head that it is internal to the bank: do not give it to the customer. An evidence export needs a reason and is audited with the person, role and a SHA-256 fingerprint.
- **Match.** A run reads the hub's order report for a business date and compares by end-to-end id. It changes no order. A mismatch becomes work only when a maker takes it into repair. An order only the hub holds becomes a money case. A run is idempotent for the day.

| Role | Scopes | May |
|---|---|---|
| `payments-ops-maker` | `svc:payments.ops.read`, `svc:payments.ops.make` | read repair and money cases, claim, check the hub, prepare, run a match |
| `payments-ops-checker` | `svc:payments.ops.read`, `svc:payments.ops.check` | read repair and money cases, approve or reject, clear a lapsed lease, export unmasked evidence with a reason |
| `payments-ops-viewer` | `svc:payments.ops.read` | search, read a trace and the match, export masked evidence; no repair or money cases (D-158) |

Maker and checker also handle limits, switches and blocks, where one asks and a different person approves. Only a checker approves or lifts a block (D-150). Both decide call-back holds and recalls. A payment held for a check needs a maker and a checker, as below. The scopes for this are `payments:operator`, `svc:payments.callback-ops`, `svc:payments.recall-approve` and `svc:payments.held-decisions`. A viewer has none of them.

## Decide a payment held for a check

Two people decide, through the API (D-148, D-149). A back-office screen follows later.

1. The maker proposes: `POST /api/v1/held-payment-decisions` with `paymentId`, `outcome` (`RELEASE` lets it go, `REFUSE` stops it) and a `reason`. The answer shows when the hold ends and the seconds left.
2. A different person with the checker role reads it with `GET /api/v1/held-payment-decisions/{decisionId}`, then calls `:approve`, or `:reject` with a reason. Send the `ETag` of the read as `If-Match`.
3. After an approval the payment is let go or refused at once. After a `:reject` it stays held, and a maker can propose again.

Before you approve, look at `nameCheckEnded` in the answer. When it is `true`: "The name check has ended. If you let this go, it will be refused." Nothing is sent then. When it is `false`, the name check is still valid, or it is renewed before the payment is sent (D-156): the payee is looked up again and must be the same person at the same bank, otherwise nothing is sent. Read again just before you approve. A payment that needs no name check does not show the field.

Set an alert on refused renewals: `sum by (reason) (increase(name_check_renewals_total{outcome="REFUSED"}[15m])) > 0`. The reason is in the metric, in the log of `payments` and in the table `pay_name_check_renewal`; the customer reads one general text. `NO_ANSWER` or `TRIES_USED` points to the hub. For every other reason nothing needs repair: the customer checks the name again and starts a new payment.

The hold ends 24 hours after it began (`HELD_PAYMENT_EXPIRY_HOURS`). A waiting proposal does not stop the clock, and after the end nobody can decide. Every command needs an `Idempotency-Key`; sending it again with the same key gives the first answer and changes nothing.

| Answer | Meaning |
|---|---|
| `403` | The person is not a maker (propose) or a checker (decide), the token lacks the scope or the claim `linked_customer_id`, or it is the person's own payment |
| `409` | Another proposal is waiting, the payment is no longer held, or the time has run out |
| `412` | The proposal changed since it was read. Read it again |
| `422 FOUR_EYES_REQUIRED` | The person who proposed cannot decide, nor anyone who holds a customer id the proposer also holds |

Who proposed, who decided, when, why and the outcome are in the decision itself and in the table `pay_held_payment_audit`, which can only be added to. The table also records refused attempts by a signed-in operator who holds the scope: a wrong role, the same person twice, the person's own payment or a missing `linked_customer_id`, with the person, the step and the code. A call without the scope is refused with `403` and is not recorded. The payment trace shows who and the outcome, never the reason, because a viewer reads it.

A payment that was started before this release can only be refused, because no process would send it on (`409 HELD_PAYMENT_RELEASE_NOT_ALLOWED` for a release). `POST /api/v2/payment-orders/{paymentId}:block` answers `409 PAYMENT_STATE_CONFLICT` for a held payment until its hold has ended: before that two people refuse it here. The old service route `POST /api/v2/payment-orders/{paymentId}:clear-review` releases nothing any more: it answers `409 PAYMENT_STATE_CONFLICT`, is recorded with the calling client and logged as a warning. An integration that called it must use the decision routes.

```mermaid
sequenceDiagram
  autonumber
  participant M as Maker (aisha)
  participant C as Checker (daniel)
  participant Pay as payments
  participant Hub as payment hub
  M->>Pay: :claim (15-minute lease)
  M->>Pay: :check-hub
  Pay->>Hub: status query, outside any transaction
  Hub-->>Pay: "no such order"
  M->>Pay: :prepare RELEASE
  Note over Pay: AWAITING_APPROVAL, evidence stored
  alt maker approves own preparation
    M->>Pay: :approve
    Pay-->>M: 403, four eyes
  else a second person approves
    C->>Pay: :approve
    Pay-->>C: case DONE, order FAILED, nothing sent to the hub
  end
```

## Configure it

All under `payments.ops.*`, each with a default and a validation:

| Setting | Default | Effect |
|---|---|---|
| `roles.*` | the three role names above | Realm role names |
| `repair.lease` | 15 minutes | How long a claim holds |
| `repair.evidence-max-age` | 1 hour | How old hub evidence may be to act on |
| `repair.flag-after-rejections` | `2` | Rejections before a case is flagged |
| `match.ours-only-grace` | 5 minutes | Grace before "ours only" counts as a mismatch |
| `sla.repair-by-kind`, `sla.repair-default` | 4 hours for an `UNKNOWN` order | When a case shows as late |
| `evidence.min-reason`, `evidence.max-reason` | see `application.yml` | Length of the export reason |
| `evidence.notice` | "Internal to the bank. Do not give to the customer." | The line at the head of every evidence file |

### A bank with its own realm: take the operator scopes away from viewers

Earlier releases gave the three scopes above to everyone with the role `payments-operator`. A viewer needs that role to read, so a viewer could also ask for and approve limits, switches and blocks, release or cancel a held payment, and decide a recall (#665). An update does not change a realm that exists. In Keycloak, in this order:

1. Give every person who does this work the role `payments-ops-maker` or `payments-ops-checker`. Someone with only `payments-operator` loses these rights in step 3. The two roles also open the repair queue.
2. **Do not skip this step: without it every operator is locked out after step 3.** Open the operator client, tab Client scopes, the scope that ends in `-dedicated`, tab Scope. If "Full scope allowed" is off, assign the realm role `payments-operator`. If it is on, there is nothing to do. Repeat for each client in `PAYMENTS_OPERATOR_CLIENTS`.
3. In each of the client scopes `payments:operator`, `svc:payments.callback-ops` and `svc:payments.recall-approve`, tab Scope, first assign `payments-ops-maker` and `payments-ops-checker`, then remove `payments-operator`. Keep this order: Keycloak gives a client scope with no role to everyone who signs in at that client, viewers too.
4. Leave the role `payments-operator` on every operator, viewers too. The API refuses everyone without it.
5. Sign in again as each role. A maker and a checker open Limits and switches (`GET /api/v1/bank-limit-changes` answers `200`). A viewer finds a payment with Search, has no Approvals in the menu, and gets `403` from the same address. A token issued before step 3 keeps its scopes until it expires.
6. Look for decisions viewers made in the past. Limits, switches and blocks are in `GET /api/v1/payment-control-audits`, held payments in the table `pay_callback_hold_audit`, recalls in `pay_recall_audit`.

### A bank with its own realm: let makers and checkers decide held payments

An update does not change a realm that exists. Until these steps are done, nobody can use the decision API (`403`) and a held payment waits until its time runs out. In Keycloak, in this order:

1. Finish the section above first. Makers and checkers must hold their own role.
2. Create the client scope `svc:payments.held-decisions`: protocol OpenID Connect, type None, "Include in token scope" on.
3. In its tab Scope, assign `payments-ops-maker` and `payments-ops-checker`. **Do this before step 5:** Keycloak gives a client scope with no role to everyone who signs in at that client, viewers too.
4. In its tab Mappers, add an audience mapper with the custom audience `payments`, and a user attribute mapper from `linked_customer_id` to the claim `linked_customer_id` (String, multivalued, access token only). `svc:payments.recall-approve` has the same two. Every maker and checker needs a value in the user attribute `linked_customer_id`: the customer ids the person holds at the bank, or `NONE`. Without a value the API answers `403 FOUR_EYES_IDENTITY_UNKNOWN`.
5. Open the operator client, tab Client scopes, and add the scope as Default. Give it to no service client. Repeat for each client in `PAYMENTS_OPERATOR_CLIENTS`.
6. Sign in again as each role. For a maker and a checker `GET /api/v1/held-payment-decisions` answers `200`, for a viewer `403`.

Passwords of the demo users come from `OPERATOR_AISHA_PASSWORD`, `OPERATOR_DANIEL_PASSWORD` and `OPERATOR_MEI_PASSWORD`; the realm file holds demo defaults only.

## Run it

`tools/demo-m5.sh` runs twenty-five checks against the seeded unknown payment (`pmt_01JD0000000000000000SEED01`, S$250.00).

Output on a stack after `make demo-up`, 25 of 25 checks:

```
== 0. Sign in and make two payments to look at
PASS: 1 two payments of Satish ran to the end
== 1 to 8. Resolve an unknown payment with a second person
PASS: 2 the queue lists the unknown payment with reason, age and amount
PASS: 3 a checker cannot claim the case
PASS: 4 the maker claims it and holds a lease
...
== 16. No token
PASS: 25 the operator API without a token answers 401
== 25 checks: 25 PASS, 0 FAIL
RESULT: PASS
```

## Limits

- The seeded case can be resolved once. A second run stops at check 1 and says so. Run `make demo-reset` for a fresh seed.
- The back office calls `payments` directly with scope plus role until `backoffice-bff` is built (D-141).
- Two contract exceptions were granted by the product owner for this work: D-142 (scope `svc:payments.trace-write` on `POST /api/v1/payment-orders/{paymentId}/rule-decisions`) and D-143 (`POST /hub/v1/mandates:apply-account-state`). Each lists its oasdiff finding in an ignore file that is deleted with #411.
