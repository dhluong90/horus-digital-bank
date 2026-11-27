# Features

25 features: 8 for the POC (approved by the product owner, 26 Nov 2026, D-046), 17 for the MVP (one is a stretch item). Titles are working names. Slice order for the POC: DBK-F-003 first (a thin payment end to end), then 005 and 006, then the rest.

Layers: E Edge, X Experience (BFF), P Process, S System. Rule sets are the Rule Engine decision tables a feature uses; they are described in [payments-singapore.md](architecture/payments-singapore.md) and [business-flows.md](business-flows.md). "Checked by" refers to the demo steps P1 to P3 (POC) and D1 to D5 (MVP) in the [roadmap](roadmap.md).

## Feature table

| Id | Feature and outcome | Layers | Rule sets | Stage | Checked by |
|---|---|---|---|---|---|
| DBK-F-001 | Customer: Sign In to the PWA | E X S | none | POC | P1 |
| DBK-F-002 | Customer: See Accounts and Balances | E X S | none | POC | P1, P2 |
| DBK-F-003 | Transfers: Send an Internal Transfer | E X P S | `pay-limits` | POC | P1 |
| DBK-F-004 | Transfers: See Payment Status, result pushed | X P | none | POC | P2 |
| DBK-F-005 | Payments: Apply a Daily Limit by Rule | P S | `pay-limits` | POC | P3 |
| DBK-F-006 | Cockpit: Watch a Payment Instance | P | all used | POC | P3 |
| DBK-F-007 | Ledger: Post and Sync to the Mock Core | S | none | POC | P3 |
| DBK-F-008 | Platform: One-Command Demo Stack with Seed Data | all | none | POC | P1 to P3 |
| DBK-F-009 | Payments: Pay a Mobile Number with PayNow | E X P S | `pay-rail-selection` | MVP | D1 |
| DBK-F-010 | Payments: Confirm a New Payee with Step-Up | X P S | `pay-step-up` | MVP | D1 |
| DBK-F-011 | Payments: Send Through the FAST Simulator | P S | `pay-rail-selection`, `pay-fee-fx` | MVP | D1 |
| DBK-F-012 | Payments: Reverse a Failed Payment Automatically | P S | `pay-return-handling` | MVP | D4 |
| DBK-F-013 | Payments: Pay a Bill to a Biller | E X P S | `pay-limits`, `pay-fee-fx` | MVP | D1, D3 |
| DBK-F-014 | Back Office: Add a Biller by Maker-Checker | X P S | payment-type record | MVP | D3 |
| DBK-F-015 | Back Office: Change a Limit by Maker-Checker | X P S | `pay-limits` | MVP | D2 |
| DBK-F-016 | Back Office: Sign In and Approve as Maker or Checker | E X S | none | MVP | D2, D3 |
| DBK-F-017 | Customer: Save and Reuse Beneficiaries | X S | none | MVP | D1 |
| DBK-F-018 | Customer: Set Own Limit and Pause Payments | X P S | `pay-limits` | MVP | D1 |
| DBK-F-019 | Back Office: Block and Unblock a Customer's Payments | X P S | `pay-limits` | MVP | D2 |
| DBK-F-020 | Customer: Get a Payment Alert and Receipt | P S | `pay-notification` | MVP | D1 |
| DBK-F-021 | Cockpit: Trace a Payment With Rule Versions | P | all used | MVP | D5 |
| DBK-F-022 | Payments: Schedule a Payment for Later (stretch) | X P S | `pay-cutoff-value-date` | MVP stretch | D1 if time |
| DBK-F-023 | Platform: Inject a Fault into Rail or Core | S mock | none | MVP | D4 |
| DBK-F-024 | Back Office: See Payment Types and Rules in Force | X P | all | MVP | D2, D3 |
| DBK-F-025 | Platform: Happy-Case Acceptance Report | all | none | MVP | Serenity |

The POC uses the customer screens of the chosen design direction. The full screen set is part of the full design stage.

## Dependencies

```mermaid
flowchart LR
  F3["F-003 Internal transfer"]:::host --> F9["F-009 PayNow"]:::host
  F3 --> F13["F-013 Bill payment"]:::host
  F5["F-005 Limit rule"]:::engine --> F15["F-015 Change limit"]:::client
  F16["F-016 Maker-checker sign-in"]:::client --> F14["F-014 Add biller"]:::client
  F16 --> F15
  F13 --> F14
  F9 --> F11["F-011 FAST simulator"]:::host --> F12["F-012 Reversal"]:::host
  F23["F-023 Fault injection"]:::obs --> F12
  F6["F-006 Watch instance"]:::obs --> F21["F-021 Trace"]:::obs
  classDef client fill:#E3F2FD,stroke:#1565C0,color:#16231F
  classDef host fill:#E8F5E9,stroke:#2E7D32,color:#16231F
  classDef engine fill:#E0F2F1,stroke:#00796B,stroke-width:2px,color:#16231F
  classDef obs fill:#ECEFF1,stroke:#546E7A,color:#16231F
```

## Acceptance criteria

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
| DBK-F-010 | A new payee, or an amount at or above `100000`, requires a passkey step-up bound to amount and payee; no answer in 300 s ends `EXPIRED` with nothing reserved (PAY-R-007, 029) |
| DBK-F-011 | A payment goes through the FAST simulator and waits for the acceptance message; no answer in 20 s triggers a status enquiry and never a resend (PAY-R-020) |
| DBK-F-012 | When the simulator rejects `50000`, the hold is released, the order ends `FAILED`, no posting exists and the customer is told "your money was not moved" (PAY-R-028) |
| DBK-F-013 | A bill of `8540` to Sunrise Utilities completes through FAST to the collection account; reference `12345` is rejected `BILL_REF_INVALID` (PAY-R-023, 024) |
| DBK-F-014 | A maker adds biller Island Telco; it takes effect only after a different checker approves, with no deploy, and then appears in the PWA list at once (PAY-R-032) |
| DBK-F-015 | A maker lowers the PayNow daily limit from `500000` to `300000`; the change is active only after a different checker approves and applies to the next payment (PAY-R-032) |
| DBK-F-016 | `ops.maker` and `ops.checker` sign in to the back office; a maker cannot approve their own change |
| DBK-F-017 | Satish saves Ben Lim as a payee; a newly added payee is flagged new until first paid and needs step-up (PAY-R-033) |
| DBK-F-018 | Satish sets his own daily PayNow limit at or below the bank maximum and can pause his payments; the next payment obeys it |
| DBK-F-019 | The operator blocks PayNow for Rohan; his next PayNow is rejected `PAYMENT_BLOCKED`; unblocking restores it (PAY-R-031) |
| DBK-F-020 | A completed third-party payment sends an alert and shows a receipt with reference and time; an own-account move sends no alert (PAY-R-008) |
| DBK-F-021 | One search on the payment's `uetr` shows every step and every decision with its rule set version across all layers |
| DBK-F-022 | A payment scheduled for a later value date waits on a timer, re-checks limits on the run date and then executes |
| DBK-F-023 | A control call makes the mock rail reject, stay silent or the mock core go to close-of-business, and the payment reacts as specified (PAY-R-027, 028) |
| DBK-F-024 | The back office lists each payment type with its pinned process version and the rule set versions in force |
| DBK-F-025 | One command produces a Serenity report listing each happy case with its rule-card tags and a pass or fail |
