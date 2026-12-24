# Operations: repair, trace and match

A back-office user finds any payment, sees every step and the rule versions that decided it, repairs an unknown payment with a second person's approval, and matches the day's orders to the hub. API: [payments openapi](../../../services/payments/api/openapi.yaml). The screens are in `channels/back-office-web`.

## What it does

- **Repair queue.** An order that becomes `UNKNOWN` opens a case. A maker claims it (a 15-minute lease), asks the hub for its status and prepares one action. A checker, a different person, approves or rejects. The hub's answer is the evidence: a maker cannot type "settled". Repair never resubmits to the hub.
- **Trace.** Search by party, reference, amount, date or status. The trace joins process steps, rule decisions (rule set and version), hub steps and audit rows in time order. Names are masked. An evidence export needs a reason and is audited with the person, role and a SHA-256 fingerprint.
- **Match.** A run reads the hub's order report for a business date and compares by end-to-end id. It changes no order. A mismatch becomes work only when a maker takes it into repair. An order only the hub holds becomes a money case. A run is idempotent for the day.

| Role | Scopes | May |
|---|---|---|
| `payments-ops-maker` | `svc:payments.ops.read`, `svc:payments.ops.make` | claim, check the hub, prepare, run a match |
| `payments-ops-checker` | `svc:payments.ops.read`, `svc:payments.ops.check` | approve or reject, clear a lapsed lease, export unmasked evidence with a reason |
| `payments-ops-viewer` | `svc:payments.ops.read` | search, read a trace, export masked evidence |

Maker and checker also handle limits, switches and blocks, where one asks and a different person approves, and they decide held payments and recalls. The scopes for this are `payments:operator`, `svc:payments.callback-ops` and `svc:payments.recall-approve`. A viewer has none of them.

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

### A bank with its own realm: take the operator scopes away from viewers

Earlier releases gave the three scopes above to everyone with the role `payments-operator`. A viewer needs that role to read, so a viewer could also approve limits, switches and blocks (#665). An update does not change a realm that exists. In Keycloak:

1. Give every person who asks for or approves limits, switches, blocks, held payments or recalls the role `payments-ops-maker` or `payments-ops-checker`. Someone with only `payments-operator` loses these rights in step 2. The two roles also open the repair queue.
2. In the client scopes `payments:operator`, `svc:payments.callback-ops` and `svc:payments.recall-approve`, tab Scope, assign `payments-ops-maker` and `payments-ops-checker`, then remove `payments-operator`.
3. Leave the role `payments-operator` on every operator, viewers too. Without it they cannot read.
4. Sign in as a viewer: the back office shows no Approvals, and `GET /api/v1/bank-limit-changes` answers `403`. A token issued before step 2 keeps its scopes until it expires.
5. Read the control audit for approvals made by viewers in the past.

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
