# Decisions

Decisions D-001 to D-048 were taken by the product owner on 26 Nov 2026, D-049 to D-058 on 27 Nov 2026, and D-057 to D-075 on 28 Nov 2026. D-001 to D-015 are product and scope decisions. D-016 to D-043 are architecture decisions; D-044 to D-048 are design, scope and repository decisions; D-049 to D-058 are the service catalogue, API and demo decisions; D-057 to D-075 cover MVP acceptance, Singapore production controls and plug-and-play stage toggles; the reasoning is in the [ADRs](adr/) and the [architecture overview](architecture/overview.md). Parked items are listed at the end.

## Product and scope

### D-001: Four layers with an explicit Process layer

- Decision: The layers are Edge, Experience, Process and System. The Process Engine and Rule Engine live in the Process layer. The login path stays out of the Process Engine (D-026).
- Consequence: supersedes the earlier three-tier proposal. See [ADR-0001](adr/0001-four-layer-api-architecture.md).

### D-002: HORUS is the digital layer only: sub-ledger beside the core, adapters per core

- Decision: HORUS does not build core banking. It integrates with the bank's core. A sub-ledger sits beside the core GL and syncs to it. Different cores are supported through adapters.
- Consequence: the Ledger is a sub-ledger with a sync and reconciliation path to the core; the core stays the GL and system of record. A core adapter contract is part of the System layer. See [ADR-0004](adr/0004-sub-ledger-and-core-adapter.md).

### D-003: Web and progressive web app first

- Decision: Web and PWA first. No native mobile app for now.
- Consequence: the Experience layer ships a web and PWA reference channel.

### D-004: The MVP is a few Singapore payment journeys

- Decision: The MVP demonstrates a few payment journeys from the Singapore market. Login is a thin prerequisite, not the first journey.
- Consequence: pay and transfer is the first journey family. Onboarding moves after the MVP. See [payments-singapore.md](architecture/payments-singapore.md).

### D-005: Payments follow BIAN, with one command standard and a configurable process

- Decision: Design the payment microservices to a common payment command standard following BIAN. Standardise one payment process for many payment types, process the variations in the Rule Engine, and make the payment process configurable.
- Consequence: a new payment type is added by configuration (process definition, rules, adapter mapping) under maker-checker, with no code change. If that fails, the claim is narrowed. See [ADR-0003](adr/0003-configurable-payment-process.md).

### D-006: The target is to prove the HORUS Process Engine and Rule Engine

- Decision: The product uses the HORUS Process Engine and Rule Engine to show they can carry bank payments.
- Amended the same day by D-011: the production proof is no longer part of the MVP.

### D-007: Delivery in three stages: POC, MVP, production later

- Decision: Stage 1 is a POC: a quick, demoable proof with no Cucumber. Stage 2 is the MVP: Cucumber and Rest Assured start here, and QA covers happy cases and customer demos only. Stage 3 is production, later. The whole effort proves the design and modern architecture, one standard process across payment types, configurable rules and decisions, and a digital bank that is independent, resilient and decoupled from the core.
- Consequence: the acceptance test layer (D-032) applies from the MVP.

### D-008: MVP payment use cases

- Decision: In order: (1) Internal Funds Transfer, the POC, through all four layers on the mock core with no rail; (2) Proxy Payment through PayNow and FAST, MVP; (3) Bill Payment, MVP, added by configuration only. Minimal beneficiary management and payment control management (limits, block) ship in the MVP as supporting configuration. Scheduled Payment (a timer wait) is an MVP stretch item that the product owner has not yet confirmed. MEPS+ with two approvers, FAST failure paths beyond the basics, inbound sanctions journeys and cross-border come after the MVP.
- Consequence: one `payment-order` definition covers all three (D-036).

### D-009: Licensed bank with its own core, simulated by a HORUS mock core

- Decision: The target is a licensed bank with its own core (operating model E). The POC and MVP run on a HORUS mock core with close-of-business mode and fault injection. A fintech on a sponsor bank (model F) stays a fallback. After the MVP, architecture and banking domain specialists shortlist cores with complete public APIs and pick the first real adapter. No partner bank exists yet and the search has no date.
- Consequence: adapter contract tests make the later swap safe. Nothing about a real core is built before the MVP is done.

### D-010: HORUS Digital Bank has its own repository

- Decision: A separate product repository holds the digital bank: experience, process, domain services, adapters, channels, libraries, the edge gateway, deploy and docs. It carries product code, contracts, tests and product documentation only.
- Consequence: Ledger, Customer, IAM and Notification keep their own release line and are consumed as versioned images and packages (recommended, not yet confirmed).

### D-011: MVP acceptance covers UX, architecture, function and rule flexibility, not production

- Decision: Acceptance focuses on (1) UI and UX design quality, (2) the architecture, (3) the functionality working end to end, and (4) flexible rule configuration. The working form is a five-step live demo (three use cases on the PWA; change a limit by maker-checker; add a payment type or biller by configuration; inject a fault and see compensation; trace by decision log and instance history) plus a Serenity happy-case report.
- Consequence: production-proof criteria (D-041) move to post-MVP planning. The product owner reviews the UI and UX design before any implementation, from several design samples.

### D-012: Infrastructure follows widespread choices: Kafka, Redis, PostgreSQL

- Decision: Use Kafka, Redis and PostgreSQL so HORUS is compatible with what banks already run. HORUS is Redis-protocol compatible; the bank chooses Redis or Valkey, the demo uses Redis. The permissive-licence rule applies to code dependencies HORUS ships, not to infrastructure the bank operates.
- Consequence: standards that go with it: `JdbcClient` plus Flyway for services that move money, JPA allowed for CRUD services without money, CloudEvents with a schema registry and AsyncAPI, one `horus-commons` multi-module project with a BOM, and event-driven first between layers (D-020, D-027, D-030, D-031, D-034).

### D-013: Planning past the MVP is deferred

- Decision: No roadmap, pricing or partner-bank commitment beyond the payments MVP. The product owner decides the next step after seeing how payments work. Pricing and licensing wait until the product is largely complete. The partner-bank search stays open with no date.

### D-014: The current delivery team builds the MVP first, then people join

- Decision: The delivery plan is written for the current team up to the MVP. Onboarding of more people is planned after it. There is no hiring lead time to plan for.

### D-015: Estimates are in working days of the current team, and the POC takes at most 2 working days

- Decision: Estimates rest on measured throughput of the same team on the HORUS engines (266 merged pull requests and 265 closed issues in 7 days; version 1.0.0 in 8 calendar days). Longer human-developer estimates are rejected. The POC takes at most 2 working days from the moment the design direction is picked and the repository exists.
- Consequence: the [roadmap](roadmap.md) is planned in days: POC 2 days; MVP 11 team days after Day 0 (12 elapsed with a 1-day product owner review at G1). The product owner's review time is shown separately, outside the team estimate.

## Architecture

| Id | Topic | Decision |
|---|---|---|
| D-016 | BFF per channel or one GraphQL gateway | BFF per channel, REST. MVP: customer web and PWA BFF, and back-office BFF |
| D-017 | Journeys on the Process Engine | Every stateful or multi-step journey runs as BPMN on the Horus Process Engine with Rule Engine decisions, payments first; no hand-written orchestrators. This is the proof of Horus BPM; the production proof itself is deferred (D-041) |
| D-018 | Process service packaging | One process service per business area; for the MVP a single `payment-process` holds all payment families |
| D-019 | Edge gateway | Spring Cloud Gateway as the HORUS product `platform/edge-gateway`, routes as Helm values |
| D-020 | Sync and async between layers | Event-driven first: every state-changing command is asynchronous (`202` plus a status resource, outcome by events and push); synchronous only for queries and short interactive steps. Inverts the earlier rule, now T-07; T-08 retries stays |
| D-021 | Token propagation | RFC 8693 token exchange at the BFF, cached per user and audience |
| D-022 | System-to-System and upward calls | Downward calls only; sideways through events or the Process layer; System never calls up |
| D-023 | Shared starter or templates | Templates plus small libraries plus `common-archrules` |
| D-024 | Scaffold script by kind | A scaffold script takes a kind argument: `domain`, `process`, `bff`, `edge`, `adapter` |
| D-025 | Repository for the digital bank | A separate repository holds the digital-bank layers (architecture overview, section 7) |
| D-026 | Login out of the Process Engine | Login and step-up in BFF step state (no money, under 15 minutes); the step-up decision is a Rule Engine rule inside IAM; no engine instance per login; a payment waits for step-up as a message |
| D-027 | Key-value store | Redis-protocol compatible; the bank chooses Redis or Valkey; demo and compose use Redis; docs name Valkey as an equivalent. Principle: widespread infrastructure (Kafka, Redis, PostgreSQL) |
| D-028 | Channels | Web and PWA first, one codebase served by `customer-bff`; React Native dropped from the horizon |
| D-029 | Java and Spring Boot baseline | Java 25 runtime and toolchain for services, libraries at `release 21`, Spring Boot 4.1.x (amended to 4.2.x by D-056) |
| D-030 | Persistence API | `JdbcClient` plus Flyway for every service that moves money; JPA allowed in the persistence adapter of CRUD services without money; Flyway mandatory everywhere |
| D-031 | Event topics | One topic per product or aggregate, owned by its producer; channel activity is a derived stream. CloudEvents, schema registry with compatibility rules, AsyncAPI beside OpenAPI, key `tenantId:aggregateId`, transactional outbox |
| D-032 | Acceptance test layer | Cucumber, Rest Assured, Swagger Request Validator at level 3, tags from rule-card ids, Serenity, generated `TEST-PLAN.md`; JUnit for levels 1 and 2; fakes over mocks |
| D-033 | Mock stack | WireMock in CI; one zero-dependency Node 22 mock server per external system in `libs/adapter-sdk`, with control API and seed |
| D-034 | Shared libraries | One `horus-commons` multi-module project, one version, a BOM; separate small jars; no `common-utils`; `common-money` is the only non-JDK dependency in domain code |
| D-035 | Payment microservice granularity | `payment-process`, `payments` (order and execution as modules), Ledger, reconciliation, one adapter per rail and per core family |
| D-036 | Process definitions | One `payment-order` definition for the MVP, stages as reusable sub-processes; the family split is decided when batch, mandate or inbound types arrive |
| D-037 | Payment-type configuration model | Versioned record in `payments` with maker-checker, pinning process version and naming rule sets (architecture overview, section 3.3) |
| D-038 | Core sync pattern for the MVP | Model E: customer legs per transaction, GL legs micro-batch per FAST cycle, end-of-day control totals |
| D-039 | Rail and core simulator ownership | Simulators are profiles in `libs/adapter-sdk` behind the adapter contracts, scenarios set by the banking domain specialists |
| D-040 | API style for payment initiation | Simple REST at the BFF, ISO-shaped command at Process, ISO mapping inside rail adapters |
| D-041 | Production-proof criteria for Horus BPM | Moved to post-MVP planning because the MVP is not about production (D-011) |
| D-042 | Single-domain payment sagas | Interbank moves run in `payment-process`, not in domain services |
| D-043 | Instance per instant payment | Yes, with history level `audit` for straight-through types (ADR-0003) |
| D-044 | Visual direction | The product owner's two references replace direction B. Customer PWA: white and mint, forest-green accent #0F6B47, deep-green balance card, Plus Jakarta Sans, 5-tab bar Home, Pay, Activity, Payees, Profile. Back office: dashboard layout with a light sidebar, deep-green active item, KPI cards, notifications popover. Analytics, budget, goals and investments stay out of MVP scope |
| D-045 | Design approved | The UI prototypes for the customer PWA and the back office are approved, 26 Nov 2026 (#9) |
| D-046 | POC scope | The 8 features DBK-F-001 to DBK-F-008 are approved (#2) |
| D-047 | Repository | `horus-digital-bank`, private, kept (#3) |
| D-048 | Payments and commons location | The Payments service and the `horus-commons` library both live in this repository for now (#4) |
| D-049 | Service catalogue and journey BFFs | 6 services for the POC (`edge-gateway`, `customer-bff`, `payments-bff`, `payment-process`, `payments`, `ledger`), 10 for the MVP (plus `backoffice-bff`, `iam`, `customer`, `rail-fast`); 7 later services named, not committed. The customer channel has a shell BFF and a `payments-bff` for money movement; future journey BFFs follow the split criteria of ADR-0005 (edge prefix per journey, one session with a single writer, no BFF-to-BFF calls, projections fed by events, own bulkheads, scopes and contract). Refines D-016 and amends T-06 so BFFs may also consume events for projections (#43, [ADR-0005](adr/0005-service-catalogue.md)) |
| D-050 | Where Ledger, Customer and IAM are built | In this repository as `services/ledger`, `services/customer`, `services/iam`, movable to their own repository later; the platform products have no code yet (#43) |
| D-051 | Notification and reconciliation | Both come after the MVP; the MVP alert is the payment-status push from `payments-bff` (#43) |
| D-052 | Consumer-driven contracts | Spring Cloud Contract for HTTP and Kafka contracts; Pact is revisited when a consumer outside this repository appears (#43, [ADR-0006](adr/0006-api-design-and-contract-testing.md)) |
| D-053 | Money in JSON | `{ "currency": "SGD", "amountMinor": 20000 }`: ISO 4217 code and integer minor units; no JSON number anywhere; ISO decimals only inside rail adapters (#43) |
| D-054 | API versioning | Major version in the URL (`/v1`); additive changes only within a major; breaking changes need `/v2` and a sunset date for `/v1` (#43) |
| D-055 | Event schema registry | Apicurio Registry, JSON Schema, `FULL_TRANSITIVE`, from the MVP; client code stays registry-neutral so a bank may run another compatible registry (#43) |
| D-056 | Spring Boot 4.2 baseline | The build moves from Spring Boot 4.1.3 to 4.2.0 (GA in Maven Central) because Spring Cloud 2026.0.0, which the edge needs, targets 4.2. The edge no longer overrides the compatibility verifier. D-029 is amended: Java 25 stays, Spring Boot is 4.2.x. `mvn clean verify` and `make demo` pass on 4.2.0 (#42) |
| D-057 | Home redesign direction | A, Harbour hours, tentatively approved on 27 Nov 2026 (#55). The over-limit screen shows the amount left today, when the limit resets, "Send S$X now" and "Raise my daily limit". "Split it" waits for #5. The rejected payment carries a `limit` object (`daily`, `usedToday`, `remaining`, `resetsAt`) for it |
| D-058 | Demo customer | The demo customer is Satish (C-1001), replacing the first demo customer (#55). User `satish`, display name "Satish", legal name "Satish Kumar" in the seed (surname assumed, product owner to confirm). Account numbers and balances are unchanged |

## MVP scope (28 Nov 2026)

All decided by the product owner on 28 Nov 2026 after the POC demo and the [payment process review](features.md#5-coverage-of-the-payment-process-review). Plan: [roadmap](roadmap.md); features: [features](features.md).

| Id | Topic | Decision |
|---|---|---|
| D-057 | POC accepted | The POC is accepted. The MVP starts now; the full feature list gate (G1) is passed by D-058 to D-069 (#2, #18) |
| D-058 | Internal transfer scope | Internal transfer includes third-party payees in the same bank, not only own accounts (F-026) |
| D-059 | Anti-scam duties in the MVP | Cooling-off after a new device, a customer kill switch, real-time alerts, alerts on high-risk changes and PayNow name confirmation are in the MVP (F-028, F-035, F-036, F-037) |
| D-060 | Ops floor | An `UNKNOWN` state, hold expiry and release, a four-eyes repair queue and minimal reconciliation are in the MVP, built as modules of `payments` and `ledger`, not new services (F-030, F-040 to F-042; service catalogue unchanged at 10) |
| D-061 | Core close-of-business | A payment during core close-of-business is rejected; the policy is configurable per tenant (F-031) |
| D-062 | Bill settlement | Bill payment settles over both FAST and on-us (F-013) |
| D-063 | Inbound credits | Inbound PayNow and FAST credits are in the MVP, kept thin: credit at once, unmatched to suspense and returned (F-034) |
| D-064 | MVP-must gaps and POC defects | All 23 MVP-must gaps of the review are in scope, plus the two POC defects: a limit per payment type (F-032) and an atomic daily total (F-033). The five should-do gaps (duplicate warning, scam scoring, monitoring feed, scheme returns, report-a-scam) stay out unless time remains |
| D-065 | Urgent scam block | The customer's kill switch applies at once. An operator block is applied at once and approved by a second person afterwards; an unapproved block lapses after a configurable period and is reviewed. Moved out of Parked (F-019, F-035) |
| D-066 | Scheduled payment | Stays a stretch (confirms D-008). "Split it" on the over-limit screen is hidden until Scheduled Payment ships (#5, #55); promoted into Slice 6 by D-072 |
| D-067 | Home design and demo customer | Home direction A "Harbour hours" is approved (27 Nov; "tentatively approved" by the product owner), and the demo customer Alice Tan is renamed Satish (27 Nov) (#55) |
| D-068 | Technical direction: reusable subprocesses, loose coupling | The standard payment process is composed of reusable BPMN subprocesses (call activities) for eligibility, validation, controls, limits, risk, authenticate, reserve, route, execute, post and repair. Components are loosely coupled so a new bank is adapted by configuration and adapters, not by code changes. Refines D-017 and D-036. See [ADR-0007](adr/0007-reusable-payment-subprocesses-and-bank-adaptation.md) (F-044, #127) |
| D-069 | MVP estimate | The wider scope moves the MVP plan from 11 to 16 team days; the product owner's review time is shown separately ([roadmap](roadmap.md)) |

## Singapore production and plug-and-play scope (28 Nov 2026)

Decided by the product owner on 28 Nov 2026 to make the Singapore release production-ready and ensure every stage and banking feature is plug-and-play per bank tenant and payment type.

| Id | Topic | Decision |
|---|---|---|
| D-070 | Remaining domain review gaps | Promote the five remaining domain review gaps (`G06` duplicate warning, `G12` rule-based scam and velocity scoring, `G14` AML transaction monitoring event feed, `G22` inbound `pacs.004` scheme returns, `G28` 24x7 in-app scam and dispute reporting) into Slice 6 (`DBK-F-045` to `DBK-F-049`; amends D-064) |
| D-071 | Singapore production banking controls | Add Singapore production controls in Slice 6: Money Lock balance earmarking (`G09b`, `DBK-F-050`), 24x7 Stand-In mode with catch-up core sync during Core Close-of-Business (`G16b`, `DBK-F-051`; refines D-061), outbound payment recall `camt.056`/`camt.029` (`G18b`, `DBK-F-052`), and the third reconciliation match against `camt.053` settlement statements (`G25b`, `DBK-F-053`) |
| D-072 | Scheduled payment promoted | Promote Scheduled Payment (`DBK-F-022`) into Slice 6 so future-dated transfers and "Split it" on the over-limit screen ship as part of the complete Singapore release (supersedes D-066; refines D-008) |
| D-073 | Plug-and-play stage and feature toggles | Every optional stage subprocess and sub-feature can be enabled, disabled (`SKIPPED` outcome at entry with zero downstream calls), or overridden per bank tenant and per payment type in `profiles/<tenant>/profile.yaml` without changing `payment-order.bpmn` or service code (`DBK-F-055`). Mandatory money-safety stages (`pay-funds-reservation-v1`, `pay-route-and-execute-v1`, `pay-posting-v1`) are guarded by `apply-profile.sh --check` ([ADR-0007](adr/0007-reusable-payment-subprocesses-and-bank-adaptation.md)) |
| D-074 | Child history level and table retention | Straight-through subprocess instances use configurable history level (`audit` vs `full`) per bank profile, backed by daily PostgreSQL partitioning and a 30-day hot archive for instance and history tables (resolves `Q1`, `DBK-F-054`) |
| D-075 | Singapore production roadmap | Add Milestone 5 ("Singapore Production & Plug-and-Play Proof", 4 team days) for Slice 6, moving the total team estimate from 16 to 20 team days ([roadmap](roadmap.md)) |

## Parked

| Item | State |
|---|---|
| Pricing and licensing | Deferred until the product is largely complete (D-013). The repository is proprietary, all rights reserved |
| Anything after the MVP, including the model bank | Deferred (D-013); Singapore production features in D-070 to D-074 are part of Slice 6 |
| Production-proof criteria | Post-MVP planning (D-041) |
| Real core and partner bank | No date (D-009, D-013) |
| Scheduled Payment as committed MVP scope | Promoted into Slice 6 by D-072 (supersedes D-066) |
