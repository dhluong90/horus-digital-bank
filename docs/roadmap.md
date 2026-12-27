# Roadmap: POC and MVP

_Status: plan v4, 28 Nov 2026 (POC accepted, MVP + Singapore production and plug-and-play Slice 6 approved, D-057 to D-075). Plan v3 was 28 Nov 2026. The POC is the first stage, the MVP + Singapore production baseline the second. Nothing is planned past the Singapore production baseline (D-013). Inputs: [decisions](decisions.md), [features](features.md), [business flows](business-flows.md), [architecture overview](architecture/overview.md). All durations are working days of the delivery team (basis in section 2). The product owner's review time is shown separately and is never inside the team estimate._

_Payments goal (9 Dec 2026, approved): see [roadmap-payments](roadmap-payments.md). Where the two pages differ, that one applies._

_Scope corrected on 28 Dec 2026. After the MVP: F-047 (#207), F-049 (#208, #209) and F-054 (#217). Not in this product, because the bank's hub and core do it: F-039 (D-076, D-080), F-051 (D-081) and F-053 (D-076). Replaced by D-081: F-031. That leaves 40 of the 47 post-POC features. The day estimates below are those of 28 Nov 2026._

## 1. Outcome and scope

Both stages prove one design: one standard payment process across payment types, rules and stage toggles configurable by bank staff, and a digital bank decoupled from its core. The core is a HORUS mock core (D-009). Channel: PWA (D-003), served by a channel BFF with the payments journey in its own BFF (D-049). Services: 6 in the POC (`edge-gateway`, `customer-bff`, `payments-bff`, `payment-process`, `payments`, `ledger`), 10 in the MVP and Singapore production baseline (plus `backoffice-bff`, `iam`, `customer`, `rail-fast`); see the [service catalogue](architecture/service-catalogue.md).

| | POC: one transfer through four layers | MVP + Singapore production: plug-and-play payments across types |
|---|---|---|
| Outcome | A bank architect watches one own-account transfer go from the PWA through Edge, Experience, Process and System to a mock core | A payments product owner adds a biller, toggles stages or changes a limit with maker-checker and no release, while customers use instant, scheduled and protected Singapore payment types |
| In scope | The 8 POC features (DBK-F-001 to 008) | POC plus 40 post-POC features: same-bank payees, PayNow and FAST, bill payment, alerts for incoming money, eligibility and account checks, anti-scam duties, duplicate warning, scam/mule scoring, Money Lock, inbound returns and recall requests, ops floor, maker-checker back office, scheduled payment (`DBK-F-022`), stage toggles (`DBK-F-055`), reusable subprocesses, Cucumber happy cases |
| Checked by | Three-step demo: P1 sign in and send SGD 100; P2 balance and push; P3 cockpit shows the instance, the limit decision and the rule version, and the sub-ledger entry synced to the core | Five-step live demo D1 to D5 (D-011) plus Singapore production checks and a Serenity report |

The five MVP demo steps:

| Step | What the audience sees |
|---|---|
| D1 | Three use cases on the PWA: own-account transfer, PayNow, bill payment |
| D2 | A limit changed by maker-checker, then enforced on the next payment |
| D3 | A new payment type or biller added by configuration, then used |
| D4 | A fault injected into the rail or core, then compensation |
| D5 | A payment traced through the decision log and instance history |

## 2. Basis for estimates

Estimates use the measured throughput of the same team on the HORUS engines: 266 merged pull requests and 265 closed issues in 7 days (38 a day on average, peak 95 on one day), with the Rule Engine, Process Engine and cockpit all at 1.0.0 in 8 calendar days. Design directions for this product took one day.

A four-layer payment feature is about 4 to 6 issues (one per layer plus tests). The plan takes 4 features a day for the POC (no Cucumber, simplified) and 2.4 a day for the MVP (a third of the average, to pay for four-layer integration, Cucumber and design fidelity). [ASSUMPTION: one feature is 5 issues. Test: count the issues of the first POC feature on Day 1 and rescale.]

The main schedule risk is lost time, not typing speed. The measured rate fell from 64 to 19 pull requests a day when work moved from batches to baseline checks. Causes: CI waits and full-matrix reruns, review loops, stale batch bases causing duplicate merges, false "green" claims found only on verification, and shallow design reviews costing two or three rounds.

## 3. POC plan: at most 2 working days

**Status, 26 Nov 2026:** milestone 1 (UI prototype and design approval) is done. The POC starts now.

**Day 0 must be true before the clock starts:**

1. The repository exists and the team has access.
2. The product owner has approved the design (done 26 Nov 2026, D-044 and D-045; direction B was superseded by his references, see [design directions](../design/directions/README.md)).
3. The product owner has approved the 8 POC features (the limited gate G1).
4. Docker images (PostgreSQL, Kafka) and the local build cache are warm.

| Day | Slices that must run end to end by the end of the day |
|---|---|
| Day 1 | Morning: repository and compose, mock core, one thin payment through four layers with one trace (the walking skeleton is the first slice of the build, not a stage). Frontend adapts the chosen direction's login, home, transfer, review and receipt screens. Architecture adds one ArchUnit layer rule. Afternoon: DBK-F-001, 002 and 003 real, limit rule DBK-F-005 on Rule Engine 1.0.0 as a package. End of day: P1 runs |
| Day 2 | DBK-F-004 push of the result, DBK-F-006 cockpit instance view from the engines' cockpit, DBK-F-007 sub-ledger post and sync to the mock core, DBK-F-008 seed data and one-command stack with a demo script. Product management rehearses P1 to P3 against the criteria, architecture confirms the four layers are visible, the demo video is recorded. End of day: POC demo ready |

**Cut or simplified to fit 2 days.** No full feature and flow stage and no full design stage before the POC; the existing screens are adapted, not redesigned. No separate walking-skeleton stage. Sign-in is a seeded local login behind the Edge interface (Keycloak joins in the MVP). Idempotency in PostgreSQL only (Redis joins in the MVP). Plain JSON events with the envelope, no schema registry yet. No Cucumber, no back office, no step-up, no rail, one language, one phone viewport, no security review. Design craft critique is one pass at the end of Day 2.

## 4. MVP and Singapore production plan: 20 team working days (replaces the 16-day plan)

_Updated 28 Nov 2026 after the POC was accepted and the product owner approved the wider MVP plus Slice 6 Singapore production controls and plug-and-play stage toggles (D-057 to D-075). The features-and-flows stage and gate G1 are done._

**Basis.** The engines did 266 pull requests in 7 days. This repository's POC took about 1 day for 9 pull requests. The plan of 28 Nov 2026 counted 47 post-POC features (35 MVP + 12 Slice 6 Singapore production and stage-toggle features, including Scheduled Payment `F-022`). The plan takes 2.5 to 3.5 features a day (about 3 on average), because the POC foundation exists and the subprocesses and rule sets are reused, but each feature crosses four layers, needs a Cucumber case and the UI needs design fidelity. [ASSUMPTION: 3 features a day. Test: count features merged at the end of milestone 1 (planned: 10 in 3 days) and rescale the rest.]

```mermaid
flowchart LR
  G1{{"G1 passed 28 Nov: scope approved"}}:::gate --> M1["Milestone 1: Payments built from reusable parts<br/>3 days, 8 features"]:::engine
  M1 --> M2["Milestone 2: Three payment types customers trust<br/>4 days, 10 features"]:::host
  M2 --> M3["Milestone 3: Anti-scam and controls<br/>4 days, 9 features"]:::client
  M3 --> M4["Milestone 4: Ops floor and proof<br/>3 days, 6 features"]:::obs
  M4 --> M5["Milestone 5: Singapore production & plug-and-play proof<br/>4 days, 7 features"]:::engine
  M5 --> H["Hardening and rehearsal<br/>1 day"]:::host --> A["Acceptance demo<br/>1 day"]:::host
  D["Full design incl. Home A, ops screens<br/>2 days, parallel with M1"]:::client --> G2{{"G2 product owner accepts design"}}:::gate --> M3
  classDef client fill:#E3F2FD,stroke:#1565C0,color:#16231F
  classDef host fill:#E8F5E9,stroke:#2E7D32,color:#16231F
  classDef engine fill:#E0F2F1,stroke:#00796B,stroke-width:2px,color:#16231F
  classDef gate fill:#FFF3E0,stroke:#EF6C00,stroke-width:3px,color:#16231F
  classDef obs fill:#ECEFF1,stroke:#546E7A,color:#16231F
```

| Milestone (outcome) | Days | Features | Exit gate |
|---|---:|---|---|
| 1. Payments: One Process Built from Reusable Parts. A bank architect sees the payment process assembled from subprocesses and checking eligibility, limits and holds correctly | 3 (days 1 to 3) | F-044, 027, 032, 033, 030, 026, 029, 043 | Same-bank payee payment runs through the subprocesses; two concurrent payments cannot exceed the limit; swapping the mock core adapter changes no process code |
| 2. Payments: Three Payment Types Customers Trust. Satish pays own, same-bank, PayNow and bill payees, sees names confirmed and gets alerts, and a failure recovers | 4 (days 4 to 7) | F-009, 028, 010, 011, 012, 013, 017, 020, 034, 023 | D1 and D4 rehearse green; a silent rail ends `UNKNOWN` then resolves |
| 3. Protect: Anti-Scam Duties and Bank Controls. Satish can freeze his payments; operators change limits and billers with maker-checker and no release | 4 (days 8 to 11) | F-035, 036, 037, 038, 018, 019, 016, 015, 014 | D2 and D3 green; kill switch rejects in the same second; no code for a new biller |
| 4. Operate: Ops Floor and Proof. Operations works stuck payments with four eyes and sees each morning whether our orders agree with the hub's report | 3 (days 12 to 14) | F-040, 041, 042, 024, 021, 025 | D5 green; every MVP feature green in the Cucumber report |
| 5. Singapore Production & Plug-and-Play Proof. The bank gets Money Lock, scam and mule scoring, a duplicate warning, returns and recall requests, scheduled payment, and stage toggles by profile | 4 (days 15 to 18) | F-022, 045, 046, 048, 050, 052, 055 | All 40 post-POC features green; stage toggle test proves `SKIPPED` works and mandatory stages cannot be disabled |
| Hardening and rehearsal | 1 (day 19) | none | D1 to D5 and Singapore production scenarios rehearsed |
| Acceptance demo | 1 (day 20) | none | Product owner accepts per feature |

**Team days: 20.** Scheduled Payment (F-022) is committed inside Milestone 5 (D-072).

**Product owner review time, shown separately (not team time):** G2 full design, 1 day, overlapping milestones 1 and 2 so it adds no elapsed time if answered by the end of day 7; acceptance review after the demo, 1 to 2 days. Elapsed: 21 to 22 days.

**Kill and replan criteria.** If milestone 1 yields fewer than 7 features in 3 days, rescale and cut F-052/F-022 or move F-034 and F-038 to a stub. If swapping the core adapter or toggling an optional stage needs a process code change, stop and fix the coupling before milestone 2 (D-068, D-073). Product owner decisions on dates and release stay with Luong.

## 5. Gates

| Gate | Checked by | Then |
|---|---|---|
| G1 full feature list | Outcome and criteria (product management); Singapore rules (banking domain); layer mapping (architecture); testable (QA) | Product owner approves |
| G2 full design | Design craft critique and 60-30-10 colour check (design); journeys cohesive from login (product management) | Product owner accepts |
| POC demo | Product management walks P1 to P3; architecture checks the four layers | Product owner reviews |
| MVP per feature | Cucumber green, ArchUnit clean, design confirms the screens | Feature ready for acceptance |
| Acceptance | Product management recommends; the product owner accepts per feature | Recorded per feature |

The team never accepts its own work.

## 6. Kill and replan criteria

- **POC.** If P1 does not run by the end of Day 1, cut push (F-004) to polling and the cockpit (F-006) to a read-only table. If the POC is not demoable by the end of Day 2, stop, show the product owner the gap, and do not run past Day 3 without a decision.
- **Day 0 not met.** The clock does not start.
- **Full design rejected twice.** Design makes one last round, then the product owner decides.
- **MVP backend.** If PayNow is not end to end by the end of backend day 3, stop and fix the path before more features.
- **Configuration claim.** If adding the biller needs code in any service, stop and redesign the configuration model ([ADR-0003](adr/0003-configurable-payment-process.md)).
- **A feature rejected twice.** Re-slice or cut; the product owner decides.

## 7. Parked

Pricing and licensing, anything after the Singapore production baseline, production infrastructure hardening, and a real core and partner bank (Scheduled Payment `DBK-F-022` moved into Slice 6 by D-072). See [decisions](decisions.md).
