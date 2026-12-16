# Decisions

Decisions D-001 to D-048 were taken by the product owner on 26 Nov 2026, D-049 to D-058 on 27 Nov 2026, D-057 to D-075 on 28 Nov 2026, D-076 to D-079 on 8 Dec 2026, and D-080 to D-096 on 9 Dec 2026; D-097 (the payments re-plan) was proposed on 9 Dec 2026 and decided by the product owner on 11 Dec 2026. D-098 is an architect decision of 11 Dec 2026 that applies D-080 (customer balances through `payments`). D-001 to D-015 are product and scope decisions. D-016 to D-043 are architecture decisions; D-044 to D-048 are design, scope and repository decisions; D-049 to D-058 are the service catalogue, API and demo decisions; D-057 to D-075 cover MVP acceptance, Singapore production controls and plug-and-play stage toggles; D-076 to D-078 set the payment hub boundary (the channel stops at the bank's payment hub) and amend or supersede several earlier decisions, each marked in place, D-079 names the bank boundary services ACLs, D-080 and D-081 settle the ledger and stand-in questions it left open, and D-082 and D-083 fix the payment flow style and the submission deadline; the reasoning is in the [ADRs](adr/) and the [architecture overview](architecture/overview.md). Parked items are listed at the end.

## Product and scope

### D-001: Four layers with an explicit Process layer

- Decision: The layers are Edge, Experience, Process and System. The Process Engine and Rule Engine live in the Process layer. The login path stays out of the Process Engine (D-026).
- Consequence: supersedes the earlier three-tier proposal. See [ADR-0001](adr/0001-four-layer-api-architecture.md).

### D-002: HORUS is the digital layer only: sub-ledger beside the core, adapters per core

- Decision: HORUS does not build core banking. It integrates with the bank's core. A sub-ledger sits beside the core GL and syncs to it. Different cores are supported through adapters.
- Consequence: the Ledger is a sub-ledger with a sync and reconciliation path to the core; the core stays the GL and system of record. A core adapter contract is part of the System layer. See [ADR-0004](adr/0004-sub-ledger-and-core-adapter.md).
- **Amended by D-076 and D-077 (8 Dec 2026):** settlement, GL posting and reconciliation belong to the bank's payment hub and core; the sub-ledger is paused and under review ([ADR-0008](adr/0008-channel-stops-at-payment-hub.md)). "Adapters per core" stands as one `core-acl` with a backend per core; `payment-hub-acl` is added (D-079).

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
- **Amended by D-076 and D-078 (8 Dec 2026):** PayNow and FAST payments are handed to the bank's payment hub (the `simulated` backend of `payment-hub-acl` in the MVP), not sent by HORUS; cross-border is designed as two journeys over one order model (D-078); scheduling stays with the roadmap.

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
| D-021 | Token propagation | RFC 8693 token exchange at the BFF, cached per user and audience. **Amended by D-100 (12 Dec 2026):** during M1 the exchange is used on the payment submission path only; reads keep the on-behalf headers until the follow-up (#456) moves them ([ADR-0011](adr/0011-token-exchange-on-payment-submit.md)) |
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
| D-035 | Payment microservice granularity | `payment-process`, `payments` (order and execution as modules), Ledger, reconciliation, one adapter per rail and per core family. **Superseded in part by D-076:** one adapter per rail and the `reconciliation` service leave the digital bank; one `payment-hub-acl` replaces them. `payment-process`, `payments` and the core boundary, now `core-acl` (D-079), stand |
| D-036 | Process definitions | One `payment-order` definition for the MVP, stages as reusable sub-processes; the family split is decided when batch, mandate or inbound types arrive |
| D-037 | Payment-type configuration model | Versioned record in `payments` with maker-checker, pinning process version and naming rule sets (architecture overview, section 3.3) |
| D-038 | Core sync pattern for the MVP | Model E: customer legs per transaction, GL legs micro-batch per FAST cycle, end-of-day control totals. **Superseded by D-076 for GL legs** (GL is the bank's hub and core); customer legs under review with D-077 |
| D-039 | Rail and core simulator ownership | Simulators are profiles in `libs/adapter-sdk` behind the adapter contracts, scenarios set by the banking domain specialists. **Amended by D-076 and D-079:** the `simulated` backend of `payment-hub-acl` replaces the rail simulators; simulators are ACL backends |
| D-040 | API style for payment initiation | Simple REST at the BFF, ISO-shaped command at Process, ISO mapping inside rail adapters. **Amended by D-076:** ISO mapping lives in the bank's hub; a backend of `payment-hub-acl` maps the canonical order to the hub's API |
| D-041 | Production-proof criteria for Horus BPM | Moved to post-MVP planning because the MVP is not about production (D-011) |
| D-042 | Single-domain payment sagas | Interbank moves run in `payment-process`, not in domain services. **Amended by D-076:** the interbank part ends at the hand-off to the bank's payment hub |
| D-043 | Instance per instant payment | Yes, with history level `audit` for straight-through types (ADR-0003) |
| D-044 | Visual direction | The product owner's two references replace direction B. Customer PWA: white and mint, forest-green accent #0F6B47, deep-green balance card, Plus Jakarta Sans, 5-tab bar Home, Pay, Activity, Payees, Profile. Back office: dashboard layout with a light sidebar, deep-green active item, KPI cards, notifications popover. Analytics, budget, goals and investments stay out of MVP scope |
| D-045 | Design approved | The UI prototypes for the customer PWA and the back office are approved, 26 Nov 2026 (#9) |
| D-046 | POC scope | The 8 features DBK-F-001 to DBK-F-008 are approved (#2) |
| D-047 | Repository | `horus-digital-bank`, private, kept (#3) |
| D-048 | Payments and commons location | The Payments service and the `horus-commons` library both live in this repository for now (#4) |
| D-049 | Service catalogue and journey BFFs | 6 services for the POC (`edge-gateway`, `customer-bff`, `payments-bff`, `payment-process`, `payments`, `ledger`), 10 for the MVP (plus `backoffice-bff`, `iam`, `customer`, `rail-fast`); 7 later services named, not committed. The customer channel has a shell BFF and a `payments-bff` for money movement; future journey BFFs follow the split criteria of ADR-0005 (edge prefix per journey, one session with a single writer, no BFF-to-BFF calls, projections fed by events, own bulkheads, scopes and contract). Refines D-016 and amends T-06 so BFFs may also consume events for projections (#43, [ADR-0005](adr/0005-service-catalogue.md)). **Amended by D-076:** `rail-fast` is replaced by `payment-hub-acl` (still 10 MVP services); `ledger` is paused, under review (D-077) |
| D-050 | Where Ledger, Customer and IAM are built | In this repository as `services/ledger`, `services/customer`, `services/iam`, movable to their own repository later; the platform products have no code yet (#43) |
| D-051 | Notification and reconciliation | Both come after the MVP; the MVP alert is the payment-status push from `payments-bff` (#43). **Amended by D-076:** `reconciliation` leaves the digital bank (hub and core reconcile); the digital bank keeps status matching with the hub |
| D-052 | Consumer-driven contracts | Spring Cloud Contract for HTTP and Kafka contracts; Pact is revisited when a consumer outside this repository appears (#43, [ADR-0006](adr/0006-api-design-and-contract-testing.md)) |
| D-053 | Money in JSON | `{ "currency": "SGD", "amountMinor": 20000 }`: ISO 4217 code and integer minor units; no JSON number anywhere; ISO decimals only inside rail adapters (#43). **Amended by D-076:** ISO decimals live only beyond `payment-hub-acl` |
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
| D-060 | Ops floor | An `UNKNOWN` state, hold expiry and release, a four-eyes repair queue and minimal reconciliation are in the MVP, built as modules of `payments` and `ledger`, not new services (F-030, F-040 to F-042; service catalogue unchanged at 10). **Amended by D-076 and D-077:** minimal reconciliation becomes status matching with the hub; hold expiry is under review with the Ledger |
| D-061 | Core close-of-business | A payment during core close-of-business is rejected; the policy is configurable per tenant (F-031). **Under review (ADR-0008 Q3):** cut-offs belong to the hub; proposed to use the hub's availability answer with a tenant policy `REJECT` or `QUEUE`. **Superseded by D-081 (9 Dec 2026):** stand-in during core end of day belongs to the bank's hub or core |
| D-062 | Bill settlement | Bill payment settles over both FAST and on-us (F-013). **Amended by D-076:** the hub chooses the scheme; the digital bank chooses on-us or hub |
| D-063 | Inbound credits | Inbound PayNow and FAST credits are in the MVP, kept thin: credit at once, unmatched to suspense and returned (F-034). **Amended by D-076:** the hub and core credit inbound payments and return unapplied ones; the digital bank only receives credit advices for alerts |
| D-064 | MVP-must gaps and POC defects | All 23 MVP-must gaps of the review are in scope, plus the two POC defects: a limit per payment type (F-032) and an atomic daily total (F-033). The five should-do gaps (duplicate warning, scam scoring, monitoring feed, scheme returns, report-a-scam) stay out unless time remains |
| D-065 | Urgent scam block | The customer's kill switch applies at once. An operator block is applied at once and approved by a second person afterwards; an unapproved block lapses after a configurable period and is reviewed. Moved out of Parked (F-019, F-035) |
| D-066 | Scheduled payment | Stays a stretch (confirms D-008). "Split it" on the over-limit screen is hidden until Scheduled Payment ships (#5, #55); promoted into Slice 6 by D-072 |
| D-067 | Home design and demo customer | Home direction A "Harbour hours" is approved (27 Nov; "tentatively approved" by the product owner), and the demo customer Alice Tan is renamed Satish (27 Nov) (#55) |
| D-068 | Technical direction: reusable subprocesses, loose coupling | The standard payment process is composed of reusable BPMN subprocesses (call activities) for eligibility, validation, controls, limits, risk, authenticate, reserve, route, execute, post and repair. Components are loosely coupled so a new bank is adapted by configuration and adapters, not by code changes. Refines D-017 and D-036. See [ADR-0007](adr/0007-reusable-payment-subprocesses-and-bank-adaptation.md) (F-044, #127). **Amended by D-076:** rail subprocesses give way to one hub submission stage ([ADR-0008](adr/0008-channel-stops-at-payment-hub.md)) |
| D-069 | MVP estimate | The wider scope moves the MVP plan from 11 to 16 team days; the product owner's review time is shown separately ([roadmap](roadmap.md)) |

## Singapore production and plug-and-play scope (28 Nov 2026)

Decided by the product owner on 28 Nov 2026 to make the Singapore release production-ready and ensure every stage and banking feature is plug-and-play per bank tenant and payment type.

| Id | Topic | Decision |
|---|---|---|
| D-070 | Remaining domain review gaps | Promote the five remaining domain review gaps (`G06` duplicate warning, `G12` rule-based scam and velocity scoring, `G14` AML transaction monitoring event feed, `G22` inbound `pacs.004` scheme returns, `G28` 24x7 in-app scam and dispute reporting) into Slice 6 (`DBK-F-045` to `DBK-F-049`; amends D-064). **Amended by D-076 for G22:** the hub processes inbound `pacs.004`; the digital bank applies the hub's return event to the order (`RETURNED`) and notifies the customer. G06, G12, G14 and G28 stand |
| D-071 | Singapore production banking controls | Add Singapore production controls in Slice 6: Money Lock balance earmarking (`G09b`, `DBK-F-050`), 24x7 Stand-In mode with catch-up core sync during Core Close-of-Business (`G16b`, `DBK-F-051`; refines D-061), outbound payment recall `camt.056`/`camt.029` (`G18b`, `DBK-F-052`), and the third reconciliation match against `camt.053` settlement statements (`G25b`, `DBK-F-053`). **Amended by D-076 and D-077, pending the Q1 decision:** Money Lock stays as a customer journey but the lock is a core lien; Stand-In is the bank's credit risk and moves to the core or hub (the channel only behaves correctly when the bank is in stand-in); recall becomes a recall request to the hub, which sends `camt.056` and handles `camt.029`; the `camt.053` match is superseded and moves to the bank's hub (or the later Payment Hub accelerator) |
| D-072 | Scheduled payment promoted | Promote Scheduled Payment (`DBK-F-022`) into Slice 6 so future-dated transfers and "Split it" on the over-limit screen ship as part of the complete Singapore release (supersedes D-066; refines D-008) |
| D-073 | Plug-and-play stage and feature toggles | Every optional stage subprocess and sub-feature can be enabled, disabled (`SKIPPED` outcome at entry with zero downstream calls), or overridden per bank tenant and per payment type in `profiles/<tenant>/profile.yaml` without changing `payment-order.bpmn` or service code (`DBK-F-055`). Mandatory money-safety stages (`pay-funds-reservation-v1`, `pay-route-and-execute-v1`, `pay-posting-v1`) are guarded by `apply-profile.sh --check` ([ADR-0007](adr/0007-reusable-payment-subprocesses-and-bank-adaptation.md)). **Amended by D-076:** the mandatory stages become the earmark stage (backing open, D-077) and the hub submission stage; `pay-posting-v1` is no longer mandatory and is under review with `pay-core-sync-v1` |
| D-074 | Child history level and table retention | Straight-through subprocess instances use configurable history level (`audit` vs `full`) per bank profile, backed by daily PostgreSQL partitioning and a 30-day hot archive for instance and history tables (resolves `Q1`, `DBK-F-054`) |
| D-075 | Singapore production roadmap | Add Milestone 5 ("Singapore Production & Plug-and-Play Proof", 4 team days) for Slice 6, moving the total team estimate from 16 to 20 team days ([roadmap](roadmap.md)). **Affected by D-076 to D-078:** the estimate is re-planned by the product manager |

## Payment hub boundary (8 Dec 2026)

Decided by the product owner on 8 Dec 2026 after a brainstorm on payment domain design. Research input: the banking domain note "Payment hub boundary" (8 Dec 2026). Detail: [ADR-0008](adr/0008-channel-stops-at-payment-hub.md).

| Id | Topic | Decision |
|---|---|---|
| D-076 | Channel stops at the payment hub | HORUS Digital Bank is a digital channel. Payment execution (scheme connectivity for FAST, MEPS+, GIRO and SWIFT, ISO 20022 messages, cut-offs, settlement, GL posting) belongs to the bank's payment hub and core. The digital bank integrates through one anti-corruption layer, `payment-hub-acl` (`/hub/v1`, named by D-079), instead of per-rail services. `rail-fast` (designed, not built) is dropped. Rails, settlement and a ledger become a separate, later HORUS "Payment Hub" accelerator for banks without a hub, built only when a bank needs it, implementing the same hub API. The digital bank keeps initiation (payees, scheduled and standing instructions, billers, QR), the Payment Order aggregate as the customer sees it (`INITIATED`, `VALIDATED`, `AUTHORISED`, `ROUTED`, `SENT`, then `SETTLED`, `FAILED` or `RETURNED`) in `payments` and `payment-process` with payment types as configuration profiles, customer-side controls (limits and counters, passkey step-up, cooling-off, Money Lock journey, payee name check, scam warnings), and status matching with the hub. Card issuing and authorisation are out; card management goes through the processor API (capability 07). Supersedes in part D-035 and D-038; amends D-002, D-008, D-039, D-040, D-042, D-049, D-051, D-053, D-060, D-062, D-063, D-068, D-070 (G22), D-071, D-073 |
| D-077 | Pause ledger fixes | The three blocking ledger defects of the review (core call inside a database transaction, no row locks, freeze four-eyes bypass) are paused until it is confirmed whether the core's earmark or hold API replaces our own holds (ADR-0008 Q1). **Proposed resolution, not yet decided:** drop the double-entry sub-ledger; keep a thin register in `payments` with core hold references and our idempotency keys, limit usage and Money Lock request records, with no balances and no postings; the hub does the funds check by default and a channel hold is optional for orders waiting on approval or a future date; Money Lock is a core lien; stand-in during core close-of-business is the bank's risk in the core or hub; the Ledger design is parked for model F and the Payment Hub accelerator. D-071 and DBK-F-050, DBK-F-051 are amended, pending this decision. **Decided by D-080 (9 Dec 2026)** |
| D-078 | Overseas payments | Two journeys over one Payment Order model, both executed by the hub: PayNow cross-border links (UPI India, DuitNow Malaysia, PromptPay Thailand), instant, with a per-customer corridor cap defaulting to S$1,000 a day in the profile [VERIFY per corridor]; and SWIFT remittance through the bank's correspondent network with a firm FX quote taken before the customer confirms. The digital bank supplies the quote id, purpose, originator data from KYC and the beneficiary data the corridor needs; the hub prices, screens, routes, settles and tracks. A remittance partner can sit behind the same adapter for banks without a correspondent network. Amends D-008 (cross-border no longer only "after the MVP" in design; scheduling stays with the roadmap) |
| D-079 | Bank boundary services are ACLs | Boundary services are named ACLs (`payment-hub-acl`, `core-acl`); the simulated bank is an ACL backend. Each ACL speaks the HORUS contract inside (`/hub/v1`, `/core/v1`) and has pluggable backends outside, selected per bank profile: `simulated` (the stateful test bank for development, tests and demos) and one backend per real system when a bank arrives (for example `t24`, `finacle`, `aci`). A capability matrix per backend decides how the ACL compensates or which feature toggles off (D-073). Replaces the "adapter" and "sim" wording of ADR-0004 and D-076 for the bank boundary; code renames follow with the next change to the affected services ([ADR-0008](adr/0008-channel-stops-at-payment-hub.md), "ACL contract and capability matrix") |

### Decisions superseded or amended by D-076 to D-078

| Earlier decision | Effect |
|---|---|
| D-002 sub-ledger beside the core | Amended: settlement, GL and reconciliation leave the digital bank; sub-ledger paused (D-077) |
| D-008 MVP use cases | Amended: PayNow and FAST go through the hub; cross-border designed (D-078) |
| D-035 payment microservice granularity | Superseded in part: one hub ACL instead of one adapter per rail; no `reconciliation` |
| D-038 core sync pattern | Superseded for GL legs; customer legs under review (D-077) |
| D-039 simulators | Amended: `simulated` backend of `payment-hub-acl` (D-079) |
| D-040 ISO mapping in rail adapters | Amended: ISO mapping in the bank's hub |
| D-042 interbank sagas | Amended: end at the hand-off to the hub |
| D-049 service catalogue | Amended: `payment-hub-acl` replaces `rail-fast`; `ledger` paused |
| D-051 reconciliation after the MVP | Amended: status matching with the hub only |
| D-053 ISO decimals in rail adapters | Amended: beyond `payment-hub-acl` |
| D-060 ops floor | Amended: minimal reconciliation becomes status matching; hold expiry under review |
| D-061 core close-of-business | Superseded by D-081 |
| D-062 bill settlement | Amended: the hub chooses the scheme |
| D-063 inbound credits | Amended: credited by the hub and core; the digital bank alerts only |
| D-068 reusable subprocesses | Amended: one hub submission stage instead of rail subprocesses |
| D-070 G22 inbound `pacs.004` returns | Amended: the hub processes returns; the digital bank applies the return event |
| D-071 G09b Money Lock | Amended by D-080: core lien, journey in the digital bank |
| D-071 G16b Stand-In | Amended by D-081: belongs to the core or hub; the channel behaves correctly during stand-in |
| D-071 G18b recall `camt.056`/`camt.029` | Amended: recall request to the hub; scheme messages in the hub |
| D-071 G25b `camt.053` match | Superseded: moves to the bank's hub or the later Payment Hub accelerator |
| D-073 mandatory stages | Amended: earmark stage and hub submission stage; posting no longer mandatory |
| D-075 Milestone 5 estimate | To be re-planned by the product manager |

## Ledger and stand-in (9 Dec 2026)

Decided by the product owner on 9 Dec 2026. They answer ADR-0008 Q1 and Q3. Detail: [ADR-0008](adr/0008-channel-stops-at-payment-hub.md).

| Id | Topic | Decision |
|---|---|---|
| D-080 | Drop the ledger; thin register in `payments` | `ledger` leaves the digital bank. Holds are placed in the bank's core through `core-acl`. `payments` keeps a thin register: hold references, the idempotency keys we sent, and limit counters (with Money Lock request records and their core lien references). The register holds no balances and makes no postings. Accepts the proposed resolution of D-077 (ADR-0008 Q1); the three blocking ledger defects close as obsolete; the Ledger design is parked for model F and the Payment Hub accelerator. **Reading confirmed by the product owner on 9 Dec 2026:** the hub checks funds by default (pattern A); a channel hold placed through `core-acl` is an optional tenant setting, used for orders that wait (approval pending or future-dated) (pattern B). Amends D-002, D-049, D-060, D-071 (G09b), D-073 |
| D-081 | Stand-In belongs to the bank | Stand-In while the core is closed for end of day belongs to the bank's hub or core, not to the digital bank. The digital bank does not stand in; it submits and shows the hub's answer. Supersedes D-061; answers ADR-0008 Q3; amends D-071 (G16b) and DBK-F-051 ("the channel behaves correctly when the bank is in stand-in") |

### Decisions superseded or amended by D-080 and D-081

| Earlier decision | Effect |
|---|---|
| D-002 sub-ledger beside the core | Amended: no sub-ledger in the digital bank (D-080) |
| D-049 service catalogue | Amended: `ledger` leaves the catalogue (D-080) |
| D-060 ops floor | Amended: hold expiry is a sweep of the register in `payments` (D-080) |
| D-061 core close-of-business | Superseded by D-081 |
| D-071 G09b Money Lock, G16b Stand-In | Amended: Money Lock is a core lien (D-080); Stand-In is the bank's (D-081) |
| D-073 mandatory stages | Amended: the earmark stage calls `payments`, which calls `core-acl` (D-080) |
| D-077 pause ledger fixes | Decided by D-080 |

## Payment flow (9 Dec 2026)

Decided by the product owner on 9 Dec 2026, approving the [payment flow design](architecture/payment-flow-design.md) section 8. Detail: [ADR-0008](adr/0008-channel-stops-at-payment-hub.md).

| Id | Topic | Decision |
|---|---|---|
| D-082 | Hybrid flow: orchestrated core, event-driven edges | Calls that need an answer before the next step are synchronous, short and keyed: app to `payments-bff`, `payments-bff` to `payment-process`, `payment-process` to `payments`, `iam` and `customer`, and `payments` to `payment-hub-acl` and `core-acl` up to the hub's acknowledgement (submit, status query, holds, proxy lookup). Everything after the acknowledgement is an event: the hub's statuses (hub to `payment-hub-acl` to Kafka, consumed by `payments` only) and every Payment Order change from `payments` outward, keyed `tenantId:paymentId`. The BPMN waits on order events with a timer that always ends in a status query, never a resubmit. Pure choreography is allowed only for side effects with no money and no compensation (alerts, projections, AML feed). Adds the hub `pending` status (`PDNG`) and the `AUTHORISED` to `UNKNOWN` transition to the Payment Order |
| D-083 | `validUntil` on every hub submission | Every `POST /hub/v1/payment-orders` carries `validUntil` (profile default 15 minutes for `INSTANT`). The hub, or `payment-hub-acl` on its behalf, refuses a submission it first sees after that time, so a status query that answers "not found" after `validUntil` is final: the order goes to `FAILED` with reason `NOT_RECEIVED_BY_HUB` and compensation runs. A backend that cannot honour it declares so in its capability matrix, and every such order goes to the four-eyes repair queue instead |

### Clarifications of D-082 and D-083 (9 Dec 2026, banking review of PR #267)

Consistency fixes that follow from the design approved on 9 Dec 2026. They are not new decisions.

- **D-082, one submission per payment.** A payment is submitted to the hub once, ever ("one payment is submitted once, ever", payment flow design section 6 rule 3). A hub reject, at submission or later, is final for that order; the customer makes a new order with fresh consent and step-up. `pay-repair-v1` has no retry into the hub submission stage: repair may release, mark resolved with hub evidence, or raise a case to the bank. An operations re-release (a new end-to-end id, an attempt-scoped key, maker-checker and an amount threshold) would be a new decision.
- **D-083, when "not found" is final.** `validUntil` is a receipt deadline, not an execution deadline: a hub that received an order in time may execute it after store-and-forward. "Not found" is final (`FAILED`, `NOT_RECEIVED_BY_HUB`) only when the backend declares that its hub honours `validUntil`, and only after `validUntil` plus a clock-skew grace (default 60 s). The ACL never sends after `validUntil`, but it cannot make "not found" final on the hub's behalf, because a submission sent in time can still land later; without the capability the order goes to the four-eyes repair queue, as D-083 already says. The ACL resends to its backend only when the backend declares native idempotency on our key or end-to-end id.
- **D-081 and D-082, `PDNG`.** A hub `PDNG` proves receipt: `AUTHORISED` or `UNKNOWN` moves to `ROUTED` with the flag `hubPending`; `PDNG` ranks equal to `ACCP`; while pending, the status timer and resolution deadline pause and a stand-in deadline applies; a later `ACCP`, `ACSP`, `ACSC` or `RJCT` is accepted.

## Payment Order v2 (9 Dec 2026)

Confirmed by the product owner on 9 Dec 2026. Detail: [ADR-0009](adr/0009-one-payment-order-variation-by-configuration.md); contract in issue #279.

| Id | Topic | Decision |
|---|---|---|
| D-084 | One Payment Order for every payment method | Process, API specification and data object are the same for every payment method. A method varies only by Rule Engine rule sets, bank profile configuration, or a separate plug-in component. The payment type is a bank profile code, the creditor is chosen by kind (`ACCOUNT`, `PROXY`, `BILLER`, `OVERSEAS`), and the order states are those of ADR-0008. Goal: complete every payment capability on this one contract (milestone 0: `/api/v2/payment-orders`, before #274) |

## Payments goal (9 Dec 2026)

Decided by the product owner on 9 Dec 2026 ("everything now"), approving the six items of the payments goal and its roadmap ([roadmap-payments.md](roadmap-payments.md)). The DB-Q numbers are the open questions of the [capability model](capabilities/capability-model.md) (PR #266); DB-Q-03, 04, 05 and 11 stay open.

| Id | Topic | Decision |
|---|---|---|
| D-085 | Payments goal, 8 milestones, estimate and kill criteria approved | Goal and acceptance test as written in section 1 of the roadmap. Milestones M0 to M7 in the order and dependencies shown, 14.5 AI-team days plus 1.5 for D-094 and D-095 (16 in total, range 12 to 18, about 10 to 11 working days elapsed). The three kill criteria in section 5 of the roadmap are the trigger for a re-plan. Tiến creates the issues for M0 and M1 now and for each later milestone one milestone ahead |
| D-086 | DB-Q-01: retail only | The next releases serve retail customers only. The party model stays able to hold a business party; SME approval matrices and bulk payments are not built |
| D-087 | DB-Q-02: cards integrated | The card processor stays the record; HORUS owns card journeys and passes controls through. Paying the bank's own card is a biller settled by the processor or core |
| D-088 | DB-Q-06: electronic cheques dropped | Sub-capability 06.12 is dropped. "Stop a cheque" through the core only if a bank asks |
| D-089 | DB-Q-07: deferred payment merged, VTS is an adapter | Deferred payment is merged into scheduled payment (06.7). VTS is treated as an ACL backend, not a journey. Confirming the source bank's meaning stays a follow-up, not a blocker |
| D-090 | DB-Q-08: history read from the core | Transaction history is read from the core through `core-acl` and enriched with HORUS payment detail; it is never copied into HORUS |
| D-091 | DB-Q-09: notification stays as D-051 | For the payments goal, alerts go out as pushes from `payments-bff` (D-051). Notification becomes a shared service before onboarding or cards start |
| D-092 | DB-Q-10: money cases on the Process Engine | Money and scam cases (repair, recall, scam, disputes) run on the HORUS Process Engine; general service goes to the bank's CRM through an adapter |
| D-093 | DB-Q-12: one back-office shell | One back-office app with role-based areas, one sign-in, one queue model and one audit trail for all staff |
| D-094 | Scope addition: PayNow proxy registration | Registering and managing the customer's own PayNow proxy (receive money) is in the payments goal, as a hub or core call through the ACLs |
| D-095 | Scope addition: GIRO direct debit set-up with eDDA | Setting up and cancelling a GIRO direct debit with eDDA consent is in the payments goal, as a hub or core call through the ACLs. D-094 and D-095 add about 1.5 days (assigned to M1 to M3 by Tiến when the issues are made) |
| D-096 | An reviews every payments pull request | An (security reviewer) reviews and approves every payments pull request, together with Kiến. This overrides the "An only on sensitive changes" rule for payments work until the acceptance in M7 |

## Payments re-plan (9 Dec 2026)

Proposed by Mai (product manager) after kill criterion 2 of the payments roadmap fired: the simulator check (#288) found nine gaps, not two or fewer. The goal, scope and milestone order of D-085 stand. Because the estimate grows 22%, past the 20% bound, the new total waits for the product owner's decision; the lane and the triage proceed meanwhile because they change neither goal nor scope.

| Id | Topic | Decision |
|---|---|---|
| D-097 | Payments re-plan: simulator readiness lane, new estimate, ledger-era triage | **Status: decided by Luong on 11 Dec 2026** (option 1, accepted as extended: new total about 21 AI-team days, range 18 to 23.5; #369, #370, #371 and #372, about 1.6 days, added as M1 scope; #203 stays in M2; #208 and #209 stay in the backlog). Original proposal: (1) A simulator readiness lane starts now beside M1: each gap issue sits in the milestone that first needs it and blocks the named milestone issues (#346 M1; #347, #348 M2; #350 M3; #349 and #275 M4; #351 M5; #352, #353 M6). (2) #355 (payment-process reads accounts from the core, not the ledger) joins M1. (3) Estimate 19.5 AI-team days (range 16.5 to 22), up from 16: lane 2.5, M1 +0.5, M2 +0.5; about 11 to 12 working days elapsed. Critical path unchanged (M0, M1, M2, M5, M7); #348 must merge before #306. (4) Ledger-era triage of 33 open issues: 3 kept in milestones (#191 M1; #160, #203 M2), 13 kept in the backlog after M7 (#185, #207, #208, #209, #217, #192 to #196, #198 to #200), 7 closed as replaced (#163, #164, #173, #174, #184, #190, #205), 8 closed as obsolete (#161, #162, #183, #186, #197, #210, #211, #216), 2 closed as delivered once Kiến confirms (#188, #189). (5a) M1 additions after An's review: #363 (pin CI actions, about 0.1 day) and #364 (proxy lookup abuse controls, inside #292; must land before #292 and #293 ship); total unchanged. (5) Kill criterion 3 is measured on M1's original issues only. Options for the product owner: accept 19.5 days (recommended), or hold at about 19.25 by moving #203 to the backlog. Detail: [roadmap-payments.md](roadmap-payments.md) section 4a |

## Architect decisions (11 Dec 2026)

Taken by Kiến (program architect) inside existing product owner decisions; no product owner decision is needed because D-080 stands.

| Id | Topic | Decision |
|---|---|---|
| D-098 | Customer balances without the ledger (#403) | `payments` exposes a read-only `POST /api/v1/accounts/balances:query` (payments contract 0.5.0, additive): at most 50 core account ids and a `customerId`, tenant from the token, scope `svc:payments.balances.read` held by `customer-bff-svc` only. It reads each account from the core through `core-acl` on every call, answers only the accounts the core says the customer owns, and stores no balance, so D-080 stands. A down core is `503 CORE_UNAVAILABLE`, never a stale balance. `customer-bff` takes the account list from the `customer` relationships (`GET /api/v1/parties/{partyId}/account-relationships`, customer contract 0.2.0, additive) and drops `LEDGER_URL`; the compose demo runs without `ledger`. Amends the `customer-bff` row of the [service catalogue](architecture/service-catalogue.md) and the T-01 note in [api-design-principles.md](architecture/api-design-principles.md): `payments` serves the balance reads a BFF needs, and `core-acl` keeps one caller. Option 2 (a second `core-acl` caller) is rejected |

## Own-bank name check masking (12 Dec 2026)

Decided by the product owner on 12 Dec 2026.

| Id | Topic | Decision |
|---|---|---|
| D-099 | Mask own-bank holder name on payee check (#370) | The own-bank name check endpoint returns a masked holder name, not the full name. Masking rule: retain the first word in full; every subsequent word becomes its first letter plus "***" (example: "Tan Wei Ming" → "Tan W*** M***"). Masking is performed server-side in the owning service (`payments` or `payment-hub-acl`), and the full name is never transmitted to the BFF or the app. Context: An (security) temporarily accepted the full name, tracked in #420 and the threat model; implementation is in progress under #420 |

## Token exchange on payment submit (12 Dec 2026)

Decided by the product owner on 12 Dec 2026 on #402 (option C of the decision brief).

| Id | Topic | Decision |
|---|---|---|
| D-100 | Token exchange on payment submit only in M1 (#402) | Amends D-021. The payments BFF exchanges the logged-in customer's token (RFC 8693) for a short-lived token bound to the `payment-process` audience on the payment **submission** path only, and `payment-process` takes the customer and tenant from that verified token, not from `X-Customer-Id` or `X-Tenant-Id`. Async downstream work keeps the process's own service token. Reads (balances, payment status, payees) keep the on-behalf headers until after M1; moving them is a named follow-up (#456) that must be finished **before any bank pilot or customer demo outside HORUS**. Estimate about 1 AI-day on top of M1. Implementation issue: #455. See [ADR-0011](adr/0011-token-exchange-on-payment-submit.md) |

Step-up scope (#398): the step-up design and the rule that `svc:on-behalf` is for iam only are in [ADR-0010](adr/0010-customer-step-up-behind-a-port.md).

## M2 product answers (12 Dec 2026)

Answered by Mai as product owner for use cases, on #307 and Tiến's M2 assumptions. Every value is a bank-profile value with the stated default and a named profile key; none is hard-coded. Each value is marked by source: **regulatory floor**, **market practice** or **our choice**. The Singapore wording (MAS E-Payments User Protection Guidelines and the MAS/IMDA Shared Responsibility Framework, SRF) is from Mai's and Bảo's recollection and must be checked against the published MAS and SRF texts before the bank profile is frozen [ASSUMPTION].

| Id | Topic | Decision |
|---|---|---|
| D-101 | M2 operators: API only, two seeded users (#307) | Until the M5 back office, operators use the payments operator API with two seeded operator users, one maker and one checker, different people so maker-checker is shown for real. Limit-cap changes, operator blocks and call-back hold release or cancel are scripted API calls in the M2 demo. No operator screen is built in M2. The operator API is never reachable from the customer app. Every call is audited with the operator's id |
| D-102 | Money Lock unlock: step-up and a wait only in M2 (#306) | In M2 a Money Lock is released only by the customer's step-up followed by a profile wait; no branch or call-centre channel is built (amends the "in-branch" wording of #306). A branch release by bank staff stays possible inside the bank's own core process; `payments` reconciles it from list-liens and tells the customer. Locking applies at once. During the wait the customer can cancel the unlock, with no step-up, and the lock stays. Alerts go out when the unlock is requested and when it completes. Default unlock wait: **48 hours** (`moneyLock.unlockWaitHours`; our choice, not a MAS rule), longer than the limit-raise wait because it protects the customer's own savings from a coached customer, and the customer can always choose a smaller amount of lock to begin with. Money Lock itself is voluntary market practice, not a MAS requirement. A branch and call-centre unlock is a named follow-up, **required before any Singapore pilot**: #466 |
| D-103 | Control thresholds are profile values with defaults (#300, #302, #304, #306) | Cooling-off periods, amount thresholds, scam score cut-offs and hold times are bank-profile values in the rule sets, changed without a code change and through maker-checker, never hard-coded. The profile validator (floor checks) rejects any profile value below a regulatory floor. The one regulatory floor is the SRF minimum of 12 hours after activation of a digital security token; a new device counts only when the token is re-activated on it. Defaults and keys: new-device cooling-off 12 h (`newDevice.coolingOffHours`; **regulatory floor**, a bank may set it higher); total payable during it SGD 200.00 (`newDevice.maxTotalSgd`; **our choice**, MAS sets no figure; #302 demo: SGD 500 is refused); limit-raise wait 24 h (`limits.raiseWaitHours`; **our choice**, stricter than the floor); new-payee first-day cap SGD 5,000.00 for 24 h from when the payee is added, as M1 (`payee.firstDayCapSgd`, `payee.firstDayCapHours`; **market practice**, not a MAS rule); Money Lock unlock wait 48 h (`moneyLock.unlockWaitHours`; **our choice**); scam score 0 to 100, extra warning at 40 (`scam.warnScore`), call-back hold at 70 (`scam.holdScore`) (**our choice**, `pay-scam-signals`, first cut-offs [ASSUMPTION], tuned on the M2 test set before any bank pilot); call hours 08:00 to 21:00 SGT (`scamHold.callHoursStart`, `scamHold.callHoursEnd`, `scamHold.timezone`; **our choice**). Customer screens show only the customer's own limits and dates, never a bank threshold or score |
| D-104 | Customer-facing waits in M2 (#307) | There are two cooling-offs, not three: (1) the limit-raise wait, and (2) the new-device cooling-off (#302). During the new-device cooling-off the SRF restricts high-risk activities (add payee, raise limits, disable alerts), and the profile floor checks cover all of them, not only payments; the 12 h is the regulatory floor. The SRF does not ban payments and sets no SGD 200 figure. The SGD 200 total and the block on paying a new payee are our stricter choice, so the customer cannot pay a new payee, pay above the threshold in total, or raise a limit; the refusal says first that nothing was sent and gives one time: when payments open again. The new-payee first-day cap on M1 screen 30 is a cap, not a wait; it stays as built in M1, with no new screen, and is not called a cooling-off in the app. The Money Lock unlock wait and the call-back hold are waits that have their own screens. If two refusals apply, the screen shows the one that opens last |
| D-105 | Call-back hold: what the customer sees (#304) | The hold has two server times. `callBackBy`: when we will call, default 4 hours inside call hours (08:00 to 21:00 Singapore time; a hold made outside them counts from 08:00). `holdExpiresAt`: when the payment is cancelled and the reservation released if we have not reached the customer, default 24 hours from the hold. The hold screen says "We will call you by <time>" and nothing about why; Activity shows "If we cannot reach you by <date and time>, we will cancel it". Both are profile values (`scamHold.callBackHours`, `scamHold.expiryHours`; our choice, not regulated). The hold never mentions scam, fraud or risk. Neutral wording is our choice, to avoid alerting a scammer who may be coaching the customer; it is not claimed as a statutory duty. Operator release or cancel before expiry is by API (D-101) |
| D-106 | Money Lock read schema stays a separate copy for now (#306, #299) | The BFF contract has `MoneyLock` (list and unlock answers: `LOCKED` or `UNLOCKING`) and `MoneyLockRead` (read by id: also `RELEASED`). Building `MoneyLockRead` from `MoneyLock` with `allOf` is not possible today: `allOf` is an intersection, so a validator would refuse `RELEASED` against the narrower `MoneyLock` enum, and widening the `MoneyLock` enum is a breaking change for response consumers (oasdiff). The two schemas therefore stay as an interim split. They collapse into one schema (or `allOf` with no enum override) once the response-enum decision on #299 lands and the status enum is agreed once for every Money Lock response (Kiến review of #479). |
| D-107 | Response enums that will grow are open-ended (#299) | A response enum that is expected to gain values is declared `type: string` with `x-extensible-enum` listing the known values, and a description saying clients must tolerate unknown values. Adding a value to a closed response enum is a breaking change for oasdiff, so a closed enum would block every new control or status. New contracts start open-ended. One-time exception, approved by Luong on 14 Dec 2026: the existing audit `controlKind` (`GET /api/v1/payment-control-audits`) moves from a closed enum to an open one in the same change that adds `BANK_LIMIT_CAP`, with a single entry in `services/payments/api/oasdiff-err-ignore.txt`. It is not a precedent for other contracts. `BankLimitChangeStatus` stays a closed enum on purpose: it is a closed state machine (pending, approved, rejected). The AsyncAPI `controlKind` and control event `type` stay listed as enums with a note that consumers must tolerate unknown values: the event compatibility check (`api/event-compat.mjs`, AP-22) calls removing an `enum` breaking and has no exception list, so making them `x-extensible-enum` needs a decision on that rule first. The oasdiff entry is deleted in the next change after merge. |
| D-108 | Bank limit caps apply by channel (#299) | Yes. payment-process sends the channel on every limit reservation; channel cap and ALL cap both apply, stricter wins. Decided by Mai (product manager) as product owner for this use case. **Who sets it.** The payment BFF derives the channel from the client of the customer's verified token (`azp`, else `client_id`) through `payments-bff.channels.by-client` (`customer-pwa` and `customer-bff` are WEB, `customer-mobile` is MOBILE) and always sends it on the start call; a client that is not listed cannot start a payment (403 `CHANNEL_NOT_ALLOWED`). A customer never names it, and the BFF has no such request field. payment-process takes it from the start request (MOBILE or WEB, else 422) and passes it as the process variable `limitChannel` (the older variable `channel`, today `PWA`, is the customer segment channel the rule sets read and is unrelated). **No channel fails closed.** `channel` is optional on the wire so the services deploy independently, but a reservation without one is checked against every cap of the payment type: the strictest channel cap and the ALL cap. A process instance started before this release has no `limitChannel` and takes the same path. Caps and reservations accept only `ALL` or a channel in `payments.limit-channels` (default MOBILE, WEB); anything else is 422. **The daily counter is shared across channels:** it is keyed by customer, payment type and day, so a web payment uses up the mobile daily cap too. That is the stricter outcome and is intended. The reservation event `payments.limit.reserved.v1` carries the channel (`NONE` when absent) and the daily limit that applied. |
| D-109 | Screen 19 "payment changed" is dropped (#308) | Not built. A signing mismatch stays `PENDING_AUTH` and iam keeps answering `STEP_UP_INVALID`; payments passes `422 STEP_UP_INVALID` on and payment-process keeps counting it towards `maxRefusedSigns`, which ends the order when the limit is reached. No new iam refusal code, no `PAYMENT_CHANGED` reason code, no change to iam, payments or payment-process. The order is immutable and payments rebuilds the binding from it, so a mismatch comes only from a faulty client or tampering, never from a normal customer; a specific reason would tell a tamperer which part failed and costs three services plus an iam security review for a case customers do not meet. The client-facing answer stays generic. In addition, when a binding mismatch happens iam or payments logs it and publishes a distinct internal security event (no customer-visible change) so fraud operations can alert on it; this needs no new client contract. The refusal counter is shared with the other signing refusals deliberately, so an attacker cannot probe by mixing mismatches with other refusals without hitting `maxRefusedSigns`. The app shows the generic "That did not match" with a way to try again. Revisit only if a real flow can change an order after creation. Decided by Mai (product manager) as product owner for this use case. |
| D-110 | Own-account transfers are exempt from name screening (#309 D4) | Yes. A transfer between two accounts of the same customer at our bank sends no counterparty name and skips counterparty name screening; the customer was screened at onboarding and is under ongoing monitoring. This is risk-based market practice (a bank "should" screen counterparties in proportion to risk), not an exemption written into MAS or FATF rules, so the bank profile owns the choice. Our docs had no earlier rule (D-058 only widens internal transfer to same-bank third parties). Conditions: (1) payments decides "own account" server-side, never from a client flag; (2) exempt only when both accounts have the same customer id, so a person's company account is a different customer and is screened; (3) a joint account is exempt only when the holders on both sides are identical; (4) trust, nominee, custodial, escrow and power-of-attorney accounts are never exempt; (5) exempt only an active customer with no sanctions, PEP or freeze hold; (6) if the ownership lookup fails, the payment is screened; (7) third-party same-bank and other-bank payees are still screened and fail closed on a missing name; limits, fraud and velocity still apply; (8) the audit event records `screening: EXEMPT_OWN_ACCOUNT`, both account ids and the customer id. Also fixes the `tools/smoke.sh` own transfer. Decided by Mai (product manager) as product owner for this use case. |
| D-111 | A scheduled payment on a non-working day runs the next working day (#311) | Yes. A payment set for a weekend or Singapore public holiday runs on the next working day, as Singapore banks do; #311 already uses the bank calendar. A repeating plan keeps its original date, so a Sunday run does not move later months. The server computes the date; the app only shows it. Decided by Mai (product manager) as product owner for this use case. |
| D-112 | A direct debit limit is capped at the organisation's request (#313, #314) | The billing organisation sets the most per collection; the customer may agree to it or go lower, never higher. Lowering needs no step-up. Raising it back toward the request needs step-up because it widens what can be taken. Approve and cancel keep step-up. Decided by Mai (product manager) as product owner for this use case. |
| D-113 | Recall: 30 days, Pay Anyone and PayNow proxy only (#319) | FAST and PayNow are irrevocable, so recall is a request the receiving bank must agree to. The window is 30 days from settlement, a profile value (`recall.windowDays`, default 30). Allowed for Pay Anyone by account and PayNow proxy that the customer sent and that have settled. Not allowed for bills (the biller owns the dispute), the customer's own card or loan, GIRO or eDDA debits (a separate dispute route), SGQR merchant payments, or scheduled orders not yet settled (those are cancelled). Older cases are a dispute. The server decides; the app shows the button only when the read allows it. Reasons are mistake, wrong amount, something else; anything that sounds like a scam goes to the scam channel. Decided by Mai (product manager) as product owner for this use case. |
| D-114 | Card and loan figures appear only when the processor returns them (#310) | Card: statement balance, minimum due and due date. Loan: monthly instalment and due date; a loan has no statement balance or minimum due. The app shows a row only when the processor returns it. The ACL contract (#310) carries these fields and marks arrears as not requested. Decided by Mai (product manager) as product owner for this use case. |
| D-115 | Inbound credit note shows on the detail screen only (#321) | The payer's note is free text from another person and a lock screen is public, so it never appears in the push or the alert list. The detail screen shows it as escaped plain text, cut at 35 characters. The payer's name stays masked. Decided by Mai (product manager) as product owner for this use case. |
| D-116 | Activity: 20 entries per page, 12 months back (#322) | The first page holds 20 entries and the customer can go back 12 months. Older entries stay on statements. Decided by Mai (product manager) as product owner for this use case. |
| D-117 | M3 direct debits have no expiry; M4 has no direction filter (#313, #322) | A direct debit is valid until the customer cancels it. #313 drops the expiry from its acceptance criteria (comment on #313). A request nobody answers lapses on the organisation's own expiry and the server returns it as expired; no new screen. The Activity in and out filter is not in #322 and is cut from M4 unless Kiến confirms `core-acl` can filter by direction at no cost. Decided by Mai (product manager) as product owner for this use case. |
| D-118 | Activity is shown per account (#322) | The activity list is shown for one account, selected by `accountId`; there is no combined view across accounts in M4. A combined view is parked. Decided by Mai (product manager) as product owner for this use case (comment 7766197961 on #322). `core-acl` reads one account per call (#349). |
| D-119 | A lien on a restricted account is accepted for any reason except CLOSED (#347) | A lien moves no money, so the bank can lock funds on an account it has already restricted, dormant or blocked. Only a `CLOSED` account is refused, and an account with an active lien cannot be closed. A compliance lien on a partly spent credit locks the lesser of the credit and the available balance. Decided by Bảo (banking domain expert). |
| D-120 | A compliance lien is invisible to the customer and the sender (#347) | Toward the customer and the sender a compliance lien is an ordinary posted credit with a lower available balance: no hold line and no reason, so that nothing tips them off. Only internal callers see the lien. Releasing it needs a maker-checker `approvalReference`. Decided by Bảo (banking domain expert), reviewed by An (security). |
| D-121 | eDDA request lifetime defaults to 7 days per tenant (#350) | The request lifetime is a tenant setting, default 7 days, and is the lesser of the organisation's own expiry and the bank's maximum; the customer gets a reminder before it lapses. [ASSUMPTION] for the bank to confirm; a bank sets its own value in its profile. Proposed by Bảo (banking domain expert). |
| D-123 | Recall in M4 is a service-owned case in `payments`; it moves to the Process Engine on stated conditions (#319, #514) | Proposed by architecture, to be accepted by the product owner. `payments` owns the recall case (four-eyes approval, hub call outside any transaction, a sweeper that retries `APPROVED` cases the hub has not accepted) and `recalls` stays a feature switch. It moves to `payment-inbound-return` on the Process Engine when a bank needs an approval path configuration cannot express, the case gains waits of its own, a second accelerator needs the case, or the machine outgrows six states. See [ADR-0013](adr/0013-recall-is-a-service-owned-case-in-payments.md). |
| D-122 | Step-up on scheduled and recurring plans: on create, not on skip, stop or cancel (#311, #312) | **Create** (and raising the amount of an existing plan) follows the same server-side step-up rule as a one-off payment: step-up when the payee is new, when the amount of one payment is at or above the profile threshold, or during the new-device cooling-off (D-104). The rule runs once, on the amount of one payment, and the approval covers the whole schedule; the customer is not asked again on the day. A plan to a payee already paid under the threshold needs no step-up. Lowering the amount needs none. Any change to the payee, the destination account, the frequency or the run count is treated as a new plan and runs the same step-up rule, so a stolen session cannot redirect an existing plan. **Skip one payment, stop a plan and cancel a scheduled payment need no step-up** beyond the signed-in session: each can only reduce or stop money going out, and the customer can create the plan again. The app shows a plain confirm sheet, as in the M3 prototype (screens 17, 19, 22). Each is idempotent, writes an audit event with the actor and the occurrence, and sends the customer an alert (D-059), so a stolen session that stops a rent plan is seen at once. A cancel is refused once the payment is `ROUTED`. Acceptance notes for #311: the cancel-versus-`ROUTED` check is one atomic conditional transition with a concurrency test; skip, stop and cancel alerts cannot be switched off and are emitted together with the audit event; a failed run is never silently cancelled. On the day, limits, screening and fraud checks re-run as already decided; step-up is not prompted because the customer is not present, so a run that fails a check is refused and the customer is told. Direct debit rules stay as D-112: that mandate is a standing authority held by a third party, so approve, raise and cancel keep step-up. This matches Singapore practice and MAS TRM, which ask for stronger authentication on actions that add payees or raise exposure, not on actions that cut it. [ASSUMPTION] the profile threshold is the existing M2 payment step-up amount, so no new setting; Kiến confirms the key name in #311. [ASSUMPTION] a bank may choose to require step-up to stop or cancel in its profile; test it with the pilot bank's security team before any Singapore pilot. Decided by Mai (product manager) as product owner for this use case, raised by An (security) on PR #512. |

## Parked

| Item | State |
|---|---|
| Pricing and licensing | Deferred until the product is largely complete (D-013). The repository is proprietary, all rights reserved |
| Anything after the MVP, including the model bank | Deferred (D-013); Singapore production features in D-070 to D-074 are part of Slice 6 |
| Production-proof criteria | Post-MVP planning (D-041) |
| Real core and partner bank | No date (D-009, D-013) |
| HORUS Payment Hub accelerator | Built only when a bank without a hub needs it (D-076) |
| Ledger for model F (fintech on a partner bank) | Design parked, not deleted (D-080) |
| Scheduled Payment as committed MVP scope | Promoted into Slice 6 by D-072 (supersedes D-066) |
