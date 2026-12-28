# Features

This page numbers 55 features. It shows scope, not delivery status. Where it differs from the [payments roadmap](roadmap-payments.md) (approved 9 Dec 2026), that roadmap applies.

| Scope today | Features | Count |
|---|---|---:|
| POC, accepted on 28 Nov 2026 (D-057) | F-001 to F-008 | 8 |
| MVP | All others in section 2 | 40 |
| After the MVP (moved out on 23 Dec 2026) | F-047 (#207), F-049 (#208, #209), F-054 (#217) | 3 |
| Not in this product: the bank's payment hub and core do it | F-039 (D-076, D-080), F-051 (D-081), F-053 (D-076) | 3 |
| Replaced by D-081 | F-031 | 1 |

Titles are working names. The demo customer is Satish (D-067).

Sections: 1 POC features, 2 MVP by journey, 3 in and out, 4 dependencies, 5 coverage of the payment process review, 6 acceptance criteria. Rule sets are Rule Engine decision tables, described in [payments-singapore.md](architecture/payments-singapore.md) and [business-flows.md](business-flows.md). Demo steps P1 to P3 (POC) and D1 to D5 (MVP) are in the [roadmap](roadmap.md). Layer codes: E Edge, X Experience (BFF), P Process, S System.

## 1. POC features (accepted)

| Id | Feature and outcome | Layers | Rule sets | Checked by |
|---|---|---|---|---|
| DBK-F-001 | Customer: Sign In to the PWA | E X S | none | P1 |
| DBK-F-002 | Customer: See Accounts and Balances | E X S | none | P1, P2 |
| DBK-F-003 | Transfers: Send an Internal Transfer | E X P S | `pay-limits` | P1 |
| DBK-F-004 | Transfers: See Payment Status, result pushed | X P | none | P2 |
| DBK-F-005 | Payments: Apply a Daily Limit by Rule | P S | `pay-limits` | P3 |
| DBK-F-006 | Cockpit: Watch a Payment Instance | P | all used | P3 |
| DBK-F-007 | Ledger: Post and Sync to the Mock Core | S | none | P3 |
| DBK-F-008 | Platform: One-Command Demo Stack with Seed Data | all | none | P1 to P3 |

## 2. MVP features by journey

The MVP demo steps are D1 to D5 in the roadmap; every MVP feature below is checked by a Cucumber happy case and listed in the acceptance report (F-025).

### Pay: customers move money

| Id | Feature | Outcome |
|---|---|---|
| DBK-F-026 | Payments: Pay a Same-Bank Payee | Satish pays a friend who banks with us, inside the bank, and sees it land at once. |
| DBK-F-009 | Payments: Pay a Mobile Number with PayNow | Satish pays a mobile number in seconds after seeing the registered name. |
| DBK-F-011 | Payments: Send Through the FAST Simulator | A payment reaches another bank through FAST and waits for the scheme answer, never resending. |
| DBK-F-013 | Payments: Pay a Bill over FAST or On-Us | Satish pays a utility bill to a validated biller, over FAST or inside the bank (D-062). |
| DBK-F-017 | Customer: Save and Reuse Beneficiaries | Satish saves payees once and pays them again in two taps. |
| DBK-F-010 | Payments: Confirm a New Payee with Step-Up | Every payment to a new payee, and every large amount, needs a passkey tap bound to amount and payee. |
| DBK-F-028 | Payments: Confirm the Payee Name Before Paying | The customer sees who will receive the money before approving, which stops wrong-payee and scam payments. |
| DBK-F-020 | Customer: Get a Payment Alert and Receipt | Every outgoing third-party payment sends a real-time alert and a receipt. |
| DBK-F-034 | Payments: Receive PayNow and FAST Credits | Satish gets an alert when PayNow or FAST money arrives. The bank's hub and core credit it, and return money that fits no account (D-063, D-076). |
| DBK-F-029 | Payments: Route On-Us or Over FAST by Rule | The bank, not code, decides whether a payment goes inside the bank or over FAST. |

### Protect: anti-scam duties

| Id | Feature | Outcome |
|---|---|---|
| DBK-F-035 | Protect: Freeze Payments with a Kill Switch | One tap stops every digital payment out of the account, at once. |
| DBK-F-036 | Protect: Cooling-Off After a New Device | A thief with a freshly enrolled device cannot move large money for 12 hours. |
| DBK-F-037 | Protect: Alert on High-Risk Changes | The customer hears about risky changes in real time and has a 'not you' path. |
| DBK-F-038 | Protect: Screen Payees Against Sanctions | A possible sanctions hit never reaches the rail unreviewed. |
| DBK-F-018 | Customer: Set Own Limit and Pause Payments | Satish sets his own limit per payment type and can pause his payments. |
| DBK-F-019 | Back Office: Block and Unblock a Customer's Payments | Operations stops a customer's payments at once and a second person approves afterwards (D-065). |

### Trust: the process stays correct

| Id | Feature | Outcome |
|---|---|---|
| DBK-F-027 | Payments: Check Eligibility and Account Before Paying | A frozen, dormant or restricted customer or account is refused with a clear code before any money is held. |
| DBK-F-030 | Payments: Show Unknown Outcomes as Pending | When the network goes silent the customer is told 'we are checking', never 'failed' when money may have moved. |
| DBK-F-031 | Payments: Reject During Core Close of Business | Replaced by D-081. The bank's hub may keep a payment pending while the core is closed, and the customer sees that. |
| DBK-F-032 | Payments: Set Limits per Payment Type | Each payment type has its own bank cap and the customer can only go lower. |
| DBK-F-033 | Payments: Count the Daily Total Without Gaps | Two payments sent at the same moment cannot both slip under the daily limit. |
| DBK-F-012 | Payments: Reverse a Failed Payment Automatically | A failed payment returns the money and tells the customer, with no manual work. |
| DBK-F-039 | Ledger: Post Fees, Payables and Settlement | Not in this product (D-076, D-080). The bank's hub and core post payments, fees and tax. The optional hold is in F-040. |

### Operate: the ops floor

| Id | Feature | Outcome |
|---|---|---|
| DBK-F-016 | Back Office: Sign In and Approve as Maker or Checker | Operators sign in as maker or checker and cannot approve their own change. |
| DBK-F-014 | Back Office: Add a Biller by Maker-Checker | Operations adds a biller with maker-checker and no release. |
| DBK-F-015 | Back Office: Change a Limit by Maker-Checker | Operations changes a limit with maker-checker and the next payment obeys it. |
| DBK-F-024 | Back Office: See Payment Types and Rules in Force | Operations sees each payment type and the rules in force. |
| DBK-F-040 | Ops: Release Expired Holds | Funds are never stuck on hold with no end date. A bank can turn on a hold in its core for payments that wait; it is off by default, and `payments` keeps its reference and expiry (D-080). |
| DBK-F-041 | Ops: Work the Repair Queue with Four Eyes | Payments that need a human land in one queue, and no one can fix their own item. |
| DBK-F-042 | Ops: Match Payments With the Hub Every Morning | Operations sees each morning whether our orders agree with the hub's report for the day before. |

### Prove: evidence for banks and auditors

| Id | Feature | Outcome |
|---|---|---|
| DBK-F-044 | Platform: Reusable Payment Subprocesses | A new bank adapts the payment process by configuration and adapters, not code. |
| DBK-F-043 | Platform: Keep Audit Evidence for Every Payment | Any payment can be explained to an auditor: who, from where, what they confirmed, which rules. |
| DBK-F-021 | Cockpit: Trace a Payment With Rule Versions | One search shows every step and the rule version behind it. |
| DBK-F-023 | Platform: Inject a Fault into Rail or Core | The team injects a rail or core fault and shows the payment recover. |
| DBK-F-025 | Platform: Happy-Case Acceptance Report | One command gives a report of every happy case against its rule card. |

### Singapore production and plug-and-play controls (Slice 6, D-070 to D-075)

| Id | Feature | Outcome |
|---|---|---|
| DBK-F-022 | Payments: Schedule a Payment for Later | Satish sets a bill or a payment to an account for a later day, or repeats it, and it runs with limits re-checked (D-008, D-072). PayNow and own-account transfers cannot be scheduled in the app yet. |
| DBK-F-045 | Protect: Warn on Duplicate Payments | A repeat payment to the same payee and amount within a configured window warns Satish and asks for explicit confirmation (G06, D-070). |
| DBK-F-046 | Protect: Score Scam Velocity and Mule Payees | Rapid drain, transfer bursts, and mule-list payees trigger `pay-scam-signals` and `FraudPort` for hold-for-callback or block (G12, D-070). |
| DBK-F-047 | Platform: Publish AML Monitoring Event Feed | After the MVP (#207). Planned: every final and hold state change publishes an event for the bank's MAS Notice 626 monitoring system (G14, D-070). |
| DBK-F-048 | Payments: Handle Inbound FAST Returns | The bank's hub handles the return. We apply its event, set the order to `RETURNED` and tell the customer (G22, D-070 as amended by D-076). |
| DBK-F-049 | Protect: Report a Scam or Dispute 24x7 | After the MVP (#208, #209). Planned: Satish reports a scam or dispute in the app at any hour, can trigger the kill switch, and opens a tracked 21-business-day case (G28, D-070). |
| DBK-F-050 | Protect: Lock Funds with Money Lock | Satish locks a balance tranche so it stays excluded from digital `availableBalance`; unlocking needs his step-up and then a wait set in the bank profile, 48 hours by default (G09b, D-102, D-103). |
| DBK-F-051 | Trust: Pay 24x7 Through Core Stand-In | Not in this product (D-081). Stand-in belongs to the bank's hub or core (G16b). |
| DBK-F-052 | Ops: Initiate Outbound Payment Recall | Operations requests a `camt.056` recall under four eyes and handles `camt.029` / `pacs.004` settlement outcomes (G18b, D-071). |
| DBK-F-053 | Ops: Reconcile Settlement Statement (`camt.053`) | Not in this product (D-076). The bank's hub and core reconcile settlement (G25b). |
| DBK-F-054 | Platform: Tune Child History and Partitioning | After the MVP (#217). Planned: history level per subprocess from the bank profile, daily PostgreSQL partitions and a 30-day archive (D-074). |
| DBK-F-055 | Platform: Toggle Payment Stages by Profile | Any optional stage subprocess or feature is enabled, disabled (`SKIPPED`), or overridden per bank and payment type without code changes (D-073). |

## 3. In and out

**In the MVP: 40 post-POC features.** 33 come from D-058 to D-069 and 7 from Slice 6 (`F-022`, `F-045`, `F-046`, `F-048`, `F-050`, `F-052`, `F-055`; D-070 to D-075). The plan of 28 Nov 2026 counted 47; the table at the top shows where the other 7 went. "Split it" on the over-limit screen is enabled with `F-022` (D-072).

**After the MVP:** the feed for money-laundering checks (`F-047`), scam and dispute reports with a tracked case (`F-049`), and history partitions with archive (`F-054`).

**The bank's, not in this product:** posting payments, fees and tax (`F-039`, D-076, D-080), stand-in while the core is closed (`F-051`, D-081), the settlement statement match (`F-053`, D-076), and crediting or returning incoming money (D-063 as amended by D-076).

**Out later:** a machine-learning fraud provider, GIRO payments other than direct debit set-up and cancellation (D-095), full dispute arbitration beyond reporting and recall, real FAST and PayNow certification, a real core and partner bank, and everything after the Singapore production baseline (D-013).

## 4. Dependencies

```mermaid
flowchart LR
  F44["F-044 Reusable subprocesses"]:::engine --> F27["F-027 Eligibility and account"]:::host
  F44 --> F32["F-032 Limits per type"]:::engine
  F32 --> F33["F-033 Atomic daily total"]:::engine
  F3["F-003 Internal transfer"]:::host --> F26["F-026 Same-bank payee"]:::host
  F26 --> F9["F-009 PayNow"]:::host
  F28["F-028 Confirm payee name"]:::client --> F9
  F9 --> F29["F-029 Route on-us or FAST"]:::host
  F29 --> F11["F-011 FAST simulator"]:::host
  F11 --> F13["F-013 Bill payment"]:::host
  F11 --> F30["F-030 Unknown outcomes"]:::obs
  F30 --> F12["F-012 Reversal"]:::host
  F30 --> F41["F-041 Repair queue"]:::client
  F23["F-023 Fault injection"]:::obs --> F30
  F40["F-040 Release expired holds"]:::client
  F16["F-016 Back office sign-in"]:::client --> F41
  F16 --> F14["F-014 Add biller"]:::client
  F16 --> F15["F-015 Change limit"]:::client
  F36["F-036 Cooling-off"]:::engine --> F37["F-037 High-risk alerts"]:::host
  F35["F-035 Kill switch"]:::engine --> F19["F-019 Ops block"]:::client
  F42["F-042 Reconciliation"]:::obs
  F44 --> F55["F-055 Stage toggles"]:::engine
  F35 --> F49["F-049 Scam/dispute report<br/>after the MVP"]:::client
  F50["F-050 Money Lock"]:::host
  F34 --> F48["F-048 Inbound returns"]:::host
  classDef client fill:#E3F2FD,stroke:#1565C0,color:#16231F
  classDef host fill:#E8F5E9,stroke:#2E7D32,color:#16231F
  classDef engine fill:#E0F2F1,stroke:#00796B,stroke-width:2px,color:#16231F
  classDef obs fill:#ECEFF1,stroke:#546E7A,color:#16231F
```

## 5. Coverage of the payment process review

The table maps each gap of the review to its feature. Two gaps wait until after the MVP: `G14` and `G28`. The bank's hub and core cover four: the cut-off part of `G16`, `G16b` (D-081), `G19` (D-076, D-080) and `G25b` (D-076).

| Gap | Features |
|---|---|
| G01 Customer eligibility, G02 Debit account | F-027 |
| G03 Payee and proxy, G04 FAST format, G05 Biller | F-026, F-028, F-013 |
| G06 Duplicate payment warning | F-045 |
| G07 Step-up | F-010 |
| G08 Cooling-off | F-036 |
| G09 Kill switch and blocks, G09b Money Lock | F-035, F-019, F-050 |
| G10 Notifications | F-020, F-037 |
| G11 Limits | F-032, F-033, F-018, F-015 |
| G12 Scam and velocity scoring | F-046 |
| G13 Sanctions | F-038 |
| G14 AML transaction monitoring feed | F-047, after the MVP |
| G15 Funds hold, G19 Posting | F-040 (optional hold); posting is the bank's (D-076, D-080) |
| G16 Cut-off, G16b 24x7 COB Stand-In, G17 Routing, G18 ISO 20022, G18b Outbound recalls | F-029, F-011, F-052; cut-off and stand-in are the bank's (D-076, D-081) |
| G20 Unknown outcomes, G27 Status model | F-030 |
| G21 Compensation, G22 Inbound scheme returns (`pacs.004`) | F-012, F-048 |
| G23 Repair queue, G24 Four eyes | F-041, F-014, F-015, F-019 |
| G25 Reconciliation, G25b Statement match (`camt.053`) | F-042; the statement match is the bank's (D-076) |
| G26 Audit evidence | F-043 |
| G28 24x7 scam and dispute reporting | F-049, after the MVP |
| G29 Inbound credits | F-034 (alert); the bank credits and returns (D-076) |

## 6. Acceptance criteria

Amounts are SGD in minor units (`20000` = SGD 200.00). Rule ids (PAY-R-nnn) are in [business-flows.md](business-flows.md), section 4. Seed customers are Satish Kumar and Rohan Nair.

| Id | Acceptance criterion (one line) |
|---|---|
| DBK-F-001 | Satish signs in with the seeded password and passkey and reaches Home; a wrong password shows an error and no session |
| DBK-F-002 | Home shows Everyday SGD 5,000.00 and Savings SGD 10,000.00 from the mock core, and refreshes after a payment |
| DBK-F-003 | Everyday to Savings `20000` returns `202` with a status link, ends `COMPLETED` with one core journal; a repeated Idempotency-Key returns the first order (PAY-R-021, 022, 034) |
| DBK-F-004 | The PWA receives the outcome by push within 2 seconds of completion and falls back to polling the status resource |
| DBK-F-005 | With a daily limit of `200000` and `180000` already sent, a further `30000` is rejected `LIMIT_EXCEEDED` (PAY-R-004) |
| DBK-F-006 | The cockpit shows the payment instance, each step, the limit decision and the rule version used |
| DBK-F-007 | A completed payment shows one balanced sub-ledger journal with the core journal id stored; Rohan's `40000` against `30000` available is rejected with no hold and no posting (PAY-R-026) |
| DBK-F-008 | One command starts the stack and loads the seed; the demo script runs from a fresh clone with the documented output |
| DBK-F-009 | PayNow `50000` to +65 9123 4567 shows the masked name BEN L**, completes with fee `0` and a push alert; +65 9000 0000 is rejected `PROXY_NOT_FOUND` with no hold (PAY-R-001, 011, 025) |
| DBK-F-010 | A payment to a new payee, whatever the amount (a payee not saved is new each time, D-165), or an amount at or above `100000`, requires a passkey step-up bound to amount and payee; no answer in 300 s ends `EXPIRED` with nothing reserved (PAY-R-007, 029) |
| DBK-F-011 | A payment goes through the FAST simulator and waits for the acceptance message; no answer in 20 s triggers a status enquiry and never a resend (PAY-R-020) |
| DBK-F-012 | When the simulator rejects `50000`, the hold is released, the order ends `FAILED`, no posting exists and the customer is told "your money was not moved" (PAY-R-028) |
| DBK-F-013 | A bill of `8540` to Sunrise Utilities completes through FAST to the collection account; reference `12345` is rejected `BILL_REF_INVALID` (PAY-R-023, 024) |
| DBK-F-014 | A maker adds biller Island Telco; it takes effect only after a different checker approves, with no deploy, and then appears in the PWA list at once (PAY-R-032) |
| DBK-F-015 | A maker lowers the PayNow daily limit from `500000` to `300000`; the change is active only after a different checker approves and applies to the next payment (PAY-R-032) |
| DBK-F-016 | `ops.maker` and `ops.checker` sign in to the back office; a maker cannot approve their own change |
| DBK-F-017 | Satish saves Ben Lim as a payee; a newly added payee is flagged new until its first confirmed payment, and that payment needs step-up (PAY-R-033) |
| DBK-F-018 | Satish sets his own daily PayNow limit at or below the bank maximum and can pause his payments; the next payment obeys it |
| DBK-F-019 | The operator blocks PayNow for Rohan; his next PayNow is rejected `PAYMENT_BLOCKED`; unblocking restores it (PAY-R-031) |
| DBK-F-020 | A completed third-party payment sends an alert and shows a receipt with reference and time; an own-account move sends no alert (PAY-R-008) |
| DBK-F-021 | One search on the payment's `uetr` shows every step and every decision with its rule set version across all layers |
| DBK-F-022 | A payment scheduled for a later value date waits on a timer, re-checks limits on the run date and then executes |
| DBK-F-023 | A control call makes the mock rail reject, stay silent or the mock core go to close-of-business, and the payment reacts as specified (PAY-R-027, 028) |
| DBK-F-024 | The back office lists each payment type with its pinned process version and the rule set versions in force |
| DBK-F-025 | One command produces a Serenity report listing each happy case with its rule-card tags and a pass or fail |
| DBK-F-026 | Satish pays saved payee Ben Lim's on-us account `15000`; it books internally with no rail, ends `COMPLETED` and Ben's balance rises (D-058; PAY-R-001). |
| DBK-F-027 | A payment from a frozen account is rejected `ACCOUNT_RESTRICTED` and from a dormant account `ACCOUNT_NOT_ACTIVE`, each with no hold and the rule version on the case (review stages E1 to E5, V1 to V5). |
| DBK-F-028 | PayNow to +65 9123 4567 shows `BEN L**` and needs a tap to confirm; the confirmed name is stored on the case; a bare FAST account number shows a no-name-check warning; a bad bank code or biller reference is rejected before any hold (V6 to V9). |
| DBK-F-029 | A PayNow proxy that resolves to our own bank books on-us; one that resolves elsewhere goes to the FAST simulator; changing the routing rule by maker-checker changes the next payment's route with no deploy (G16, G17, G18). |
| DBK-F-030 | A silent rail moves the order to `UNKNOWN`, the hold stays, the customer sees 'checking', and an enquiry settles it to `COMPLETED` or `FAILED`; the 13 statuses of the status model exist (G20, G27; defect D2). |
| DBK-F-031 | Replaced by D-081: when the bank's hub answers that a payment is pending, the customer reads "Pending" and is told not to pay again. |
| DBK-F-032 | Own-account, same-bank payee, PayNow and bill payment each hold a separate daily and per-payment limit; a customer limit above the bank cap is refused (defect D3, G11). |
| DBK-F-033 | Two concurrent `150000` payments against a `200000` daily limit: exactly one passes; a reject, expiry or compensation gives the amount back to the counter (defect D4). |
| DBK-F-034 | The simulator sends a PayNow credit of `10000` to Satish's mobile; the bank credits it, his balance rises and he gets an alert. A credit to an unknown account alerts nobody; the bank's hub and core return it (D-063, D-076, G29). |
| DBK-F-035 | Satish taps the kill switch; his next payment of any type is rejected `DIGITAL_PAYMENTS_FROZEN` in the same second; unfreezing needs a verified second factor (D-059, D-065; G09). |
| DBK-F-036 | After a new passkey is registered, a new payee or a payment above the cap is rejected `COOLING_OFF` for 12 hours (the period is configurable); small payments to known payees still work (D-059, G08). |
| DBK-F-037 | Adding a payee, raising a limit or enrolling a device sends an alert to the old and new contact with a 'not you' action that triggers the kill switch (D-059, G10). Built: raising a limit (asked for and started, D-159), in the app and with a general message. Not built yet: the alert for a new payee, the old and the new contact, and the 'not you' action (#185). |
| DBK-F-038 | A stub provider returns clear, possible hit and true hit: possible hit waits in review and is cleared by a checker; true hit freezes the funds; a provider outage fails closed (G13). |
| DBK-F-039 | None: not in this product (D-076, D-080). |
| DBK-F-040 | The hold is optional and off by default. Where a bank turns it on, the core holds the amount and `payments` keeps the hold's reference and expiry (D-080, G15). A hold past its expiry is released by a sweep and the customer's available balance returns; an operator can release one by four-eyes action (D-060; defect D1). |
| DBK-F-041 | An unknown outcome and a core sync failure appear in the queue with history; the maker picks retry, release, force-complete or return; a different checker approves from a diff; self-approval is refused (D-060; G23, G24). |
| DBK-F-042 | A daily run at a time the bank sets matches our orders with the hub's report for the day before and, if the report is late, tries again for two hours; a day that did not run is shown to operations; a difference becomes work only when a maker takes it (#734). |
| DBK-F-043 | One payment query returns device, authentication result, the confirmed text and amount, rule versions and every operator action; records cannot be changed (G26). |
| DBK-F-044 | The `payment-order` definition calls eligibility, validation, controls, limits, risk, authenticate, reserve, route, execute, post and repair as call activities; swapping a bank's core adapter or rule set changes no process code (D-068; [ADR-0007](adr/0007-reusable-payment-subprocesses-and-bank-adaptation.md)). |
| DBK-F-045 | Sending the same amount to the same payee within the duplicate window triggers a warning and proceeds only after explicit customer confirmation (`G06`, `D-070`). |
| DBK-F-046 | Rapid account drain (over 80 percent of available balance), burst velocity, or a `FraudPort` mule match triggers `HOLD_FOR_CALLBACK` four-eyes review or `SCAM_SIGNAL_BLOCKED` (`G12`, `D-070`). |
| DBK-F-047 | After the MVP. Every terminal and hold state change emits a schema-governed `payments.aml-monitoring.v1` event containing originator, beneficiary, UETR and rule versions (`G14`, `D-070`). |
| DBK-F-048 | When the hub reports a return, the settled order becomes `RETURNED` once and the customer gets an alert (`G22`, `D-070` as amended by `D-076`). |
| DBK-F-049 | After the MVP. Satish files a 24x7 scam or dispute report, optionally freezes digital payments immediately, and tracks the 21-business-day SLA case in back office (`G28`, `D-070`). |
| DBK-F-050 | Locking `200000` via Money Lock reduces digital `availableBalance` from `500000` to `300000` and blocks a `350000` transfer while ledger balance stays `500000`; unlock needs the customer's step-up and then the profile wait, 48 hours by default (`G09b`, `D-102`, `D-103`). |
| DBK-F-051 | None: not in this product (D-081). |
| DBK-F-052 | Operations initiates a `camt.056` recall under four eyes on a completed order and settles `camt.029` / `pacs.004` outcomes cleanly (`G18b`, `D-071`). |
| DBK-F-053 | None: not in this product (D-076). |
| DBK-F-054 | After the MVP. Subprocess history level (`audit` vs `full`) is configured in the bank profile and backed by daily PostgreSQL partitions plus 30-day archive migrations (`D-074`). |
| DBK-F-055 | Disabling an optional stage (such as `pay-screening-v1`) or feature in a bank profile returns `SKIPPED` at entry with zero downstream calls, while disabling mandatory money-safety stages is rejected by `apply-profile.sh --check` (`D-073`). |
