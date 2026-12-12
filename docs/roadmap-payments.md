# Roadmap: Payments goal

_Status: approved by the product owner on 9 Dec 2026 (D-085 to D-096). Author: Mai (product manager). Estimates are AI-team days at today's measured rate; the product owner's review time is outside them. Tiến creates the issues for M0 and M1 now and each later milestone one milestone ahead. An and Kiến review and approve every payments pull request (D-096). Re-planned on 9 Dec 2026 after the simulator check found nine gaps (D-097, section 4a); the estimate of about 21 days (range 18 to 23.5) was accepted by the product owner on 11 Dec 2026 (D-097), including four design-gap issues added to M1 (#369 to #372); #363 and #364 were added to M1 after An's review of the re-plan, with no change to the total._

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
| | Money Lock as a lien in the core, through `core-acl` | `payments` API, release job and audit built (#306); BFF routes and iam action pending |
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
| M1 | Transfers: Pay Anyone in Singapore | Pay by account, PayNow proxy with name check, and SGQR, plus payees with first-payment step-up. Demo: three payment types run the same process; only the profile differs. Added by D-097: #369 to #372 (customer routes, Harbour Bank name, name check codes, step-up), #363 (CI: pin actions to SHAs, about 0.1 day) and #364 (proxy lookup abuse controls, already counted inside #292; must land before #292 and #293 ship, An's condition) | 2 (4.85 re-planned) |
| M2 | Controls: Limits and Scam Protection That Hold | Limits per type with maker-checker, step-up, cooling-off, duplicate warning, scam scoring, kill switch, operator block, Money Lock as a core lien. Demo: a limit changed by maker-checker stops the next payment; Money Lock refuses a transfer from locked funds | 2 |
| M3 | Payments: Pay Bills and Pay Later | Bill payment, scheduled and recurring payments with checks re-run on the day and an optional channel hold, cancel. Demo: a scheduled payment runs at a simulated date and is refused because the limit changed in between | 1.5 |
| M4 | Status: Customers Always Know Where Money Is | Status push with "checking" and hub pending, recall request, returns, inbound credit alerts, receipt, history from the core. Demo: a payment is returned by the hub and the customer sees it and is alerted | 1.5 |
| M5 | Operations: Repair, Trace and Match Payments | One back-office shell: four-eyes repair queue, search and trace, audit evidence, match of our orders to hub statuses. Demo: an unknown payment is resolved by a second user with hub evidence | 2.5 |
| M6 | Overseas: PayNow Cross-Border and SWIFT with FX | Quote, purpose and beneficiary data per corridor, corridor cap, tracking. Demo: a SWIFT payment shows the firm rate and fees before confirm; a PayNow India payment stops at the cap | 2.5 |
| M7 | Acceptance: Full Payments Demo with Luong | Scripted end-to-end run of every capability, a new payment type added by configuration, fault cases, acceptance test cases. You accept or reject | 1 |

**Total as approved: 14.5 AI-team days** (range 12 to 18), plus 1.5 for proxy registration and GIRO (D-094, D-095), 16 in total. **Re-planned total: about 21 days** (range 18 to 23.5; 19.5 from the simulator check plus about 1.6 for #369 to #372), about 11 to 12 working days elapsed, because the simulator check found nine gaps (section 4a). The goal, the scope and the milestone order are unchanged. Your review time is outside these numbers.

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
  S["Simulator readiness lane, starts now, parallel to M1"]:::obs
  S -- "proxy registration" --> M1
  S -- "one balance, core liens" --> M2
  S -- "GIRO mandates" --> M3
  S -- "core entries, inbound credit" --> M4
  S -- "hub daily report" --> M5
  S -- "FX quotes, clock and tracking" --> M6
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

## 4a. Re-plan after the simulator check (D-097, 9 Dec 2026)

**Why.** Kill criterion 2 (section 5) said more than two simulator gaps means a re-plan. Kiến's check (#288, `docs/architecture/simulator-coverage.md`) found nine. None changes the design (ADR-0008 holds); each adds to one contract and its simulator. Two matter most: the simulated hub and core keep separate balances, and the simulators run on real time. Without fixing those, four demo scenes would be faked.

**What changes.** A **simulator readiness lane** starts now and runs beside M1. Each gap issue sits in the milestone that first needs it and blocks the named milestone issues, so no milestone demo starts until its gaps are merged. The lane has no dependencies of its own, so one or two agents run it in parallel with M1.

| Gap | Issue | First needed by | Blocks | Days |
|---|---|---|---|---|
| PayNow proxy registration, NRIC seed, live directory | #346 | M1 | #292, #295 | 0.25 (the rest is inside D-094) |
| Core liens: place, release, list | #347 | M2 | #306 | 0 (already inside #306) |
| Hub and core share one balance (built without #347; independent of it) | #348 | M2 | #306, #309, #320, #322 | 0.5 |
| GIRO mandates and eDDA calls, events, simulator | #350 | M3 | #313, #314, #341 | 0.25 (the rest is inside D-095) |
| Core account entries with paging | #349 | M4 | #322 | 0.25 |
| Simulated inbound credit | #275 | M4 | #321, #341 | 0 (already in M4) |
| Demo setup: turn on the shared simulator balance (needs #348, #275, #347) | #373 | M2 | #309, #320, #322 | small, not counted |
| Hub daily order status report | #351 | M5 | #330 | 0.25 |
| Firm FX quotes and cross-border seeds | #352 | M6 | #333, #334, #335, #341 | 0.5 |
| Simulator clock and overseas tracking | #353 | M6 | #336 | 0.5 |
| **Lane total** | | | | **2.5** |

**Other additions.** #355 (payment-process still reads accounts from the old ledger; must read from the core) is an M0 leftover and goes into M1, 0.25 days. Three ledger-era issues stay in scope after triage: #191 (show only the payment methods the bank's profile enables; needed so a new type appears without code) in M1, 0.25 days; #160 (release stale limit reservations) and #203 (mule-list adapter and mock, the source of the "payee risk" in scam scoring) in M2, 0.5 days together.

**New estimate by milestone.** M0 and M1 to M3 include the D-094 and D-095 work, split 0.75 days to M1 and 0.75 to M3.

| Milestone | Approved | Re-planned | Change |
|---|---|---|---|
| M0 One standard order | 1.5 | 1.5 | |
| M1 Pay anyone | 2.75 | 4.85 | #355, #191, #369 to #372 (about 1.6) |
| M2 Limits and scam | 2 | 2.5 | #160, #203 |
| M3 Bills and pay later | 2.25 | 2.25 | |
| M4 Status | 1.5 | 1.5 | |
| M5 Repair, trace, match | 2.5 | 2.5 | |
| M6 Overseas | 2.5 | 2.5 | |
| M7 Acceptance | 1 | 1 | |
| Simulator readiness lane | | 2.5 | nine gaps |
| **Total** | **16** | **about 21** | **about +5 days, +31%** |

Elapsed time grows by about one day (11 to 12 working days), because the lane runs beside M1 and M2 rather than in front of them.

**Critical path.** M0, then M1, then M2, then M5, then M7, as before. The lane joins it at one point: #348 (one balance) must merge before M2's Money Lock issue #306 starts. If it is late, M2 runs its limit and scam issues (#299 to #305) first and Money Lock last, so M2 does not wait. M4 and M6 are off the critical path, but each now waits on two lane issues (M4: #348, #349; M6: #352, #353), which is why they were the milestones at risk.

```mermaid
flowchart LR
  M0["M0 One standard order"]:::host --> M1["M1 Pay anyone"]:::client
  M1 --> M2["M2 Limits and scam"]:::client
  M2 --> M5["M5 Repair, trace, match"]:::obs
  M5 --> M7["M7 Acceptance"]:::external
  G347["Core liens #347"]:::obs --> M2
  G348["One balance #348"]:::obs
  G348 --> M2
  G348 --> M4["M4 Status"]:::client
  G349["Core entries #349"]:::obs --> M4
  G275["Inbound credit #275"]:::obs --> M4
  G347 --> G373["Demo setup #373"]:::obs
  G348 --> G373
  G275 --> G373
  G373 --> M2
  G351["Hub daily report #351"]:::obs --> M5
  G352["FX quotes #352"]:::obs --> M6["M6 Overseas"]:::client
  G353["Clock and tracking #353"]:::obs --> M6
  G346["Proxy registration #346"]:::obs --> M1
  G350["GIRO mandates #350"]:::obs --> M3["M3 Bills and pay later"]:::client
  classDef client fill:#E3F2FD,stroke:#1565C0,color:#16231F
  classDef host fill:#E8F5E9,stroke:#2E7D32,color:#16231F
  classDef external fill:#F3E5F5,stroke:#6A1B9A,color:#16231F
  classDef obs fill:#ECEFF1,stroke:#546E7A,color:#16231F
```

**Kill criterion 3 is measured on M1's original issues** (#291 to #294 and #296 to #298): the lane, #295, #355 and #191 are counted apart, so the rate check still compares like with like.

**M1 additions after An's review (11 Dec 2026).** #363 (pin CI actions to SHAs, about 0.1 day, inside the rounding of the estimate) and #364 (proxy lookup abuse controls, already counted inside #292's work) are on the M1 milestone. #364 must land before #292 and #293 ship. The 21-day total is unchanged.

**Decided by the product owner on 11 Dec 2026: option 1, extended.** He accepted the re-plan and the four design-gap issues Tiến added to M1: #369 (Payments BFF: customer routes for lookup, payees, PayNow), #370 (show the account name for Harbour Bank), #371 (name check timeout and unavailable codes) and #372 (customer step-up challenge and verify), about 1.6 days. #203 stays in M2. The 24x7 scam report and case queue (#208, #209) were not asked for and stay in the backlog. Original text follows.

**For your decision (now decided).** The total grows by 22%, just past the 20% at which I bring a re-plan back to you. Two options, neither changes the goal or scope:

1. Accept 19.5 days (my recommendation; every addition is either a simulator scene the demo needs or a check the approved scope already names).
2. Hold at about 19.25 days by moving the mule-list adapter (#203) to the backlog and scoring payee risk from a seeded list in the rule set. The demo looks the same; a bank's real mule feed would need the adapter later.

### Ledger-era issues triaged

The issues written for the ledger design (#160 to #219) were checked against M1 to M7. Kiến closed 27 that M1 to M7 replace. The remaining 33:

| Result | Issues |
|---|---|
| Kept, in a milestone | #191 (M1); #160, #203 (M2) |
| Kept, backlog after M7 (outside the approved scope) | #185 dual-contact alerts, #207 AML event feed, #208 and #209 24x7 scam report and case queue, #217 history level and partitioning; second-bank proof #192 to #196, #198 to #200 |
| Closed, replaced by M0 to M7 | #163, #164, #173, #174, #184, #190, #205 |
| Closed, obsolete by D-076, D-077, D-080, D-081 | #161, #162, #183, #186, #197, #210, #211, #216 |
| Waiting for Kiến to confirm delivered | #188 (profile schema and apply script), #189 (bank-a profile) |

The 24x7 scam report and case queue (#208, #209) are the closest to the approved scope: D-092 names scam cases, and Singapore's shared-responsibility rules expect a 24x7 report channel. Pulling them into M4 or M5 is a scope change for you, about 1 day.

## 5. Red-team: what could break this plan

1. **One contract covers every payment type.** Fails if overseas (quote, purpose, corridor data) or QR (merchant data) needs its own process step or code branch, which would break your principle. *Test now:* before M0 closes, Kiến maps all payment types onto the v2 creditor types and process stages on one page. *Kill criterion:* any type that needs a code branch in `payment-process` becomes a separate plug-in component, decided with you before M1.
2. **The simulated bank can play every scene.** Fails if the simulated hub cannot quote FX, run a cross-border corridor, return, recall, send credit advices or go pending. Then demos would be faked. *Test now:* list `/hub/v1` and `/core/v1` against each milestone demo; add every gap to the M0 contract, not later. *Kill criterion:* more than two gaps found after M0 means we re-plan M4 and M6. **Result (9 Dec 2026, #288): nine gaps; the criterion fired and the plan was re-planned (section 4a, D-097).** See [simulator coverage](architecture/simulator-coverage.md). Gap issues #346 to #353 and #275.
3. **Today's rate holds for screen-heavy work.** The 43-test day was backend work. M5 and M6 need a back-office shell, design critique by Mỹ and checks at both viewports, which cost two or three rounds before. *Test:* measure M1 (it has screens). *Kill criterion:* if M1 takes more than 3 days, I rescale everything and propose moving SWIFT to after the acceptance demo, keeping PayNow cross-border.

4. **The gap issues are as small as the check says.** Steelman: each changes one contract file, its simulator and the capability matrix, and the architect wrote them. Attack: #348 joins two simulators that were built apart, and the check was a reading of code, not a run (Docker was down). *Test:* #348 is the first lane issue started; its pull request states the design note and its size by the end of the first lane day. *Kill criterion:* if #348 is not merged when the M1 demo is recorded, M2 starts with limits and scam and leaves Money Lock last; if the lane overruns 2.5 days by more than one day, I bring the plan back to you.
5. **The check found every gap.** Fails if a scene that looked covered on paper fails when run. *Test:* each milestone's first step is to run its demo scenes' simulator calls in the CI demo job (#289) before building. *Kill criterion:* new gaps go into the lane; more than two new gaps across M2 to M6 come back to you.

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
| Re-plan after nine simulator gaps: lane, new estimate 19.5 days, triage | Decided by the product owner on 11 Dec 2026: about 21 days, with #369 to #372 added to M1 (D-097) |
