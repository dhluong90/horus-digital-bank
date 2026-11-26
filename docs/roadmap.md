# Roadmap: POC and MVP

_Status: plan v2, 26 Nov 2026, for the product owner. The POC is the first stage, the MVP the second. Nothing is planned after the MVP (D-013). Inputs: [decisions](decisions.md), [features](features.md), [business flows](business-flows.md), [architecture overview](architecture/overview.md). All durations are working days of the delivery team (basis in section 2). The product owner's review time is shown separately and is never inside the team estimate._

## 1. Outcome and scope

Both stages prove one design: one standard payment process across payment types, rules configurable by bank staff, and a digital bank decoupled from its core. The core is a HORUS mock core (D-009). Channel: PWA (D-003), served by a channel BFF with the payments journey in its own BFF (D-049). Services: 6 in the POC (`edge-gateway`, `customer-bff`, `payments-bff`, `payment-process`, `payments`, `ledger`), 10 in the MVP (plus `backoffice-bff`, `iam`, `customer`, `rail-fast`); see the [service catalogue](architecture/service-catalogue.md).

| | POC: one transfer through four layers | MVP: three payment types by configuration |
|---|---|---|
| Outcome | A bank architect watches one own-account transfer go from the PWA through Edge, Experience, Process and System to a mock core | A payments product owner adds a biller and changes a limit with maker-checker and no release, while customers use three payment types |
| In scope | The 8 POC features (DBK-F-001 to 008) | POC plus PayNow (FAST simulator), Bill Payment, beneficiaries, payment controls, maker-checker back office, fault injection, Cucumber happy cases. Stretch: Scheduled Payment |
| Checked by | Three-step demo: P1 sign in and send SGD 100; P2 balance and push; P3 cockpit shows the instance, the limit decision and the rule version, and the sub-ledger entry synced to the core | Five-step live demo D1 to D5 (D-011) and a Serenity report |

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

## 4. MVP plan: 11 team working days, 12 elapsed

```mermaid
flowchart LR
  D0{{"Day 0: repo ready, design picked, 8 POC features approved"}}:::gate
  POC["POC build and demo<br/>Days 1 to 2"]:::host
  S1["Features and flows, full and flows<br/>Days 1 to 2, in parallel"]:::host
  G1{{"G1 product owner approves full feature list"}}:::gate
  S2B["Full design, both channels<br/>2 days"]:::client
  G2{{"G2 product owner accepts the full design"}}:::gate
  B1["MVP build, backend first<br/>3 days"]:::engine
  B2["MVP build, UI and remaining<br/>4 days"]:::engine
  H["Hardening, Cucumber report, rehearsal<br/>1 day"]:::host
  A["Acceptance demo<br/>1 day"]:::host
  D0 --> POC
  D0 --> S1 --> G1
  G1 --> S2B --> G2 --> B2
  G1 --> B1 --> B2 --> H --> A
  POC -.-> B1
  classDef client fill:#E3F2FD,stroke:#1565C0,color:#16231F
  classDef host fill:#E8F5E9,stroke:#2E7D32,color:#16231F
  classDef engine fill:#E0F2F1,stroke:#00796B,stroke-width:2px,color:#16231F
  classDef gate fill:#FFF3E0,stroke:#EF6C00,stroke-width:3px,color:#16231F
```

```mermaid
gantt
  title Illustrative start Day 0 = Mon 30 Nov 2026, working days only
  dateFormat YYYY-MM-DD
  axisFormat %d %b
  excludes weekends
  section POC (team)
  POC build and demo :poc, 2026-11-30, 2d
  POC demo ready :milestone, pd, after poc, 0d
  section Define and design (team)
  Features and flows :s1, 2026-11-30, 2d
  Full design :s2b, after g1, 2d
  section Product owner review (assumed 1 day each, not team time)
  POC review, in parallel :after poc, 1d
  G1 feature list :g1, after s1, 1d
  G2 full design :g2, after s2b, 1d
  section MVP build (team)
  Backend first :b1, after g1, 3d
  UI and remaining :b2, after g2, 4d
  Hardening and rehearsal :h, after b2, 1d
  Acceptance demo :a, after h, 1d
```

| Stage | Days | Exit gate | Product owner review (outside the team estimate) |
|---|---:|---|---|
| Repository and design pick | 0 | Day 0 conditions above | Acts before the clock starts |
| POC (skeleton and build merged) | 2 | P1 to P3 run; product management and architecture sign off | POC review, in parallel with Stage 1 |
| Features and flows | 2 (parallel with POC) | Criteria testable; Singapore rules right | G1, assumed 1 day |
| Design options | done | Three directions exist; the product owner picks | Day 0 |
| Full design | 2 (parallel with backend build) | Design craft sign-off at 1440x900 and 1440x1200 | G2, overlaps backend build |
| MVP build | 7 (3 backend first, 4 with UI) | Every MVP feature green in Cucumber | none |
| Hardening and rehearsal | 1 | D1 to D5 rehearsed | none |
| Acceptance | 1 | Product owner accepts per feature | Acceptance review time after the demo |

Team days: 2 (features and flows, with POC) + 9 after G1 = 11. Elapsed with 1 day of product owner review at G1: 12. Every extra day at G1 adds a day; at G2 it adds a day only once the backend work (3 days) is done.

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

Pricing and licensing, anything after the MVP, production proofs, a real core and partner bank, and Scheduled Payment as committed MVP scope (product owner to confirm). See [decisions](decisions.md).
