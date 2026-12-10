# Roadmap: Payments goal

_Status: approved by the product owner on 9 Dec 2026 (D-085 to D-096). Author: Mai (product manager). Estimates are AI-team days at today's measured rate; the product owner's review time is outside them. Tiến creates the issues for M0 and M1 now and each later milestone one milestone ahead. An and Kiến review and approve every payments pull request (D-096)._

## 1. The goal

**A Singapore retail customer can make, schedule, track and protect every kind of payment in the HORUS Digital Bank app, and an operations user can see and repair every one of them. All of it runs through one standard payment process, API and data object, and the bank's hub executes and settles.**

How we know it is met: a final demo and acceptance test with you, run against the simulated bank. Every capability in section 2 marked "in" runs end to end. Two payment types are added or changed by profile and rule configuration only, with no code change. A fault (no hub answer, a hub reject, a return) ends in the right state with the customer told.

## 2. Payment capabilities in scope for a channel

"Built" means it runs on `main` today. "Partial" means rules or APIs exist but are not on the new contract or the ACLs.

| Group | Capability | Status |
|---|---|---|
| Initiation | Pay a payee by account, same bank or other bank (the hub chooses FAST or MEPS+) | Partial: same bank only, internal creditor only |
| | Pay a PayNow proxy (mobile, NRIC/FIN, UEN) after seeing the registered name | Partial: proxy lookup record |
| | Scan an SGQR or PayNow QR to pay | Not started (decode designed) |
| | Own-account and internal transfers | Built (ledger path; moves to the ACLs in M0) |
| | Scheduled and recurring payments, checks re-run on the day | Not started |
| | Bill payment, including the bank's own card or loan as a biller | Partial: biller list, settlement modes |
| | Payees: add, rename, delete; step-up on first payment | Partial: payee list API |
| Order and controls | Limits per payment type: bank caps by maker-checker, customer's own lower limits | Partial: limit rule set and counter |
| | Step-up and transaction signing above a threshold | Not started |
| | Anti-scam: cooling-off after a new device, duplicate warning, scam and mule scoring, call-back hold | Partial: rule sets |
| | Kill switch, operator block with four eyes, sanctions screening hook | Partial: APIs and screening port |
| | Money Lock as a lien in the core, through `core-acl` | Not started |
| Status and after-payment | Status pushed to the customer, "we are checking" when unknown, hub pending wording | Partial: push built, states ledger-era |
| | Recall request to the hub; returns applied to the order | Not started |
| | Inbound credit advices and payment alerts | Not started |
| | Receipt and transaction history read from the core | Not started |
| Operations | Repair queue with four eyes: release, resolve with hub evidence, raise a case (never resubmit) | Partial: hold expiry sweep |
| | Back-office cockpit: search and trace with rule versions, audit evidence | Partial: engine cockpit instance view |
| | Reconciliation views: our orders matched to hub statuses | Not started |
| Overseas | PayNow cross-border (India, Malaysia, Thailand) with a corridor cap | Not started |
| | SWIFT remittance with a firm FX quote shown before the customer confirms | Not started |

**Added by the product owner (D-094, D-095):** **PayNow proxy registration** (receive money) and **GIRO direct debit set-up with eDDA**. Both are hub or core calls and add about 1.5 days.

**Out.** Card issuing and card controls (they go through the processor API, not this goal). Execution, scheme messages, cut-offs, settlement, GL and full reconciliation (the bank's hub and core do these). Cheques. SME and bulk payments. Splitting an over-limit payment (low value; cut).

## 3. Milestones

Each milestone is a vertical slice that runs end to end against the simulated bank and ends with a recorded demo. Estimates are AI-team days from today's measured rate: a design, a contract and two services with about 43 tests in one day. A milestone that crosses app, process, `payments`, an ACL and UI is about 1.5 to 2.5 of those days.

| # | Milestone | Outcome and what the demo shows | Days |
|---|---|---|---|
| M0 | Payments: One Standard Order Through the Hub | Payment Order v2 (Kiến, in progress): one contract, creditor as account, proxy, biller or overseas, payment type as a profile code, ADR-0008 states. `payments` wired to both ACLs (#274, #277), `bank-a` profile cleaned of `rail-fast` and ledger stages, smoke fixed (#278). Demo: an own transfer settles through the simulated hub; a lost status is recovered by query, never resubmitted | 1.5 |
| M1 | Transfers: Pay Anyone in Singapore | Pay by account, PayNow proxy with name check, and SGQR, plus payees with first-payment step-up. Demo: three payment types run the same process; only the profile differs | 2 |
| M2 | Controls: Limits and Scam Protection That Hold | Limits per type with maker-checker, step-up, cooling-off, duplicate warning, scam scoring, kill switch, operator block, Money Lock as a core lien. Demo: a limit changed by maker-checker stops the next payment; Money Lock refuses a transfer from locked funds | 2 |
| M3 | Payments: Pay Bills and Pay Later | Bill payment, scheduled and recurring payments with checks re-run on the day and an optional channel hold, cancel. Demo: a scheduled payment runs at a simulated date and is refused because the limit changed in between | 1.5 |
| M4 | Status: Customers Always Know Where Money Is | Status push with "checking" and hub pending, recall request, returns, inbound credit alerts, receipt, history from the core. Demo: a payment is returned by the hub and the customer sees it and is alerted | 1.5 |
| M5 | Operations: Repair, Trace and Match Payments | One back-office shell: four-eyes repair queue, search and trace, audit evidence, match of our orders to hub statuses. Demo: an unknown payment is resolved by a second user with hub evidence | 2.5 |
| M6 | Overseas: PayNow Cross-Border and SWIFT with FX | Quote, purpose and beneficiary data per corridor, corridor cap, tracking. Demo: a SWIFT payment shows the firm rate and fees before confirm; a PayNow India payment stops at the cap | 2.5 |
| M7 | Acceptance: Full Payments Demo with Luong | Scripted end-to-end run of every capability, a new payment type added by configuration, fault cases, acceptance test cases. You accept or reject | 1 |

**Total: 14.5 AI-team days** (range 12 to 18), plus 1.5 for proxy registration and GIRO (D-094, D-095), 16 in total. With three to four agents in parallel, M2, M3 and M4 can overlap after M1, so the elapsed time is about 10 to 11 working days. Your review time is outside these numbers.

```mermaid
flowchart LR
  M0["M0 One standard order through the hub"]:::host --> M1["M1 Pay anyone in Singapore"]:::client
  M1 --> M2["M2 Limits and scam protection"]:::client
  M1 --> M3["M3 Pay bills and pay later"]:::client
  M1 --> M4["M4 Customers know where money is"]:::client
  M2 --> M6["M6 Overseas with FX"]:::client
  M4 --> M5["M5 Repair, trace and match"]:::obs
  M2 --> M5
  M3 --> M7["M7 Acceptance with Luong"]:::external
  M5 --> M7
  M6 --> M7
  Q["Decisions DB-Q-07, 08, 09, 10, 12"]:::external -.-> M3
  Q -.-> M4
  Q -.-> M5
  classDef client fill:#E3F2FD,stroke:#1565C0,color:#16231F
  classDef host fill:#E8F5E9,stroke:#2E7D32,color:#16231F
  classDef external fill:#F3E5F5,stroke:#6A1B9A,color:#16231F
  classDef obs fill:#ECEFF1,stroke:#546E7A,color:#16231F
```

## 4. Decisions from the capability model

Decided on 9 Dec 2026 as recommended (PR #266). DB-Q-03, 04, 05 and 11 do not touch payments and stay open.

| Decision | Blocks | Outcome | Id |
|---|---|---|---|
| DB-Q-01 Retail only or SME too? | M1 | Retail only | D-086 |
| DB-Q-02 Cards owned or integrated? | M3 | Integrated | D-087 |
| DB-Q-06 Drop cheques? | Scope | Dropped | D-088 |
| DB-Q-07 Deferred payment and VTS | M3 | Merged into scheduled payment; VTS is an ACL backend | D-089 |
| DB-Q-08 Source of history | M4 | Read from the core through `core-acl` | D-090 |
| DB-Q-09 Notification service | M4 | Keep D-051 (pushes from `payments-bff`) | D-091 |
| DB-Q-10 Cases | M4, M5 | Money cases on the Process Engine, general service to the CRM | D-092 |
| DB-Q-12 Back office | M5 | One shell, role-based areas | D-093 |

## 5. Red-team: what could break this plan

1. **One contract covers every payment type.** Fails if overseas (quote, purpose, corridor data) or QR (merchant data) needs its own process step or code branch, which would break your principle. *Test now:* before M0 closes, Kiến maps all payment types onto the v2 creditor types and process stages on one page. *Kill criterion:* any type that needs a code branch in `payment-process` becomes a separate plug-in component, decided with you before M1.
2. **The simulated bank can play every scene.** Fails if the simulated hub cannot quote FX, run a cross-border corridor, return, recall, send credit advices or go pending. Then demos would be faked. *Test now:* list `/hub/v1` and `/core/v1` against each milestone demo; add every gap to the M0 contract, not later. *Kill criterion:* more than two gaps found after M0 means we re-plan M4 and M6. *Result (9 Dec 2026, #288):* nine gaps, so the criterion is met; see [simulator coverage](architecture/simulator-coverage.md). Gap issues #346 to #353 and #275.
3. **Today's rate holds for screen-heavy work.** The 43-test day was backend work. M5 and M6 need a back-office shell, design critique by Mỹ and checks at both viewports, which cost two or three rounds before. *Test:* measure M1 (it has screens). *Kill criterion:* if M1 takes more than 3 days, I rescale everything and propose moving SWIFT to after the acceptance demo, keeping PayNow cross-border.

## 6. Approval record

| Item | Result |
|---|---|
| 1. Goal and acceptance test | Approved (D-085) |
| 2. Scope, with PayNow proxy registration and GIRO/eDDA added (+1.5 days) | Approved (D-094, D-095) |
| 3. Eight milestones, order and estimate | Approved (D-085) |
| 4. DB-Q-01, 02, 06, 07, 08, 09, 10, 12 | Approved as recommended (D-086 to D-093) |
| 5. Kill criteria as the re-plan trigger | Approved (D-085) |
| 6. Tiến creates the issues | Approved (D-085) |
| Review rule | An and Kiến approve every payments pull request (D-096) |
