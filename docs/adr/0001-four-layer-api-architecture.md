# ADR-0001: Four-layer service architecture: Edge, Experience, Process, System

- Status: Accepted for the points the product owner decided on 26 Nov 2026 (listed under "Decided points" below). Proposed for any rule not listed there
- Date: 2026-11-26
- Deciders: product owner (decides), architecture (proposes)
- Scope: every service of HORUS Digital Bank

## Context
The earlier proposal had three tiers, edge, BFF and system, with journey services as a second kind of system service. The product owner reviewed it on 26 Nov 2026 and found the Process tier missing. The target is to prove the Horus Process Engine and Rule Engine in production. HORUS builds the digital layer and integrates with the bank's core rather than building a core. Payments are the MVP, on web and PWA, with one configurable process and its variations in the Rule Engine. A process layer that is only a kind of system service hides the very thing the product must prove, and its call rules become exceptions, not a layer. Detail and diagrams: [architecture overview](../architecture/overview.md) sections 1, 2 and 6. Payments: ADR-0003. Sub-ledger and core: ADR-0004.

## Decision
Every service sits in one of four layers. These are Edge (a thin gateway with no business logic), Experience (one BFF per channel with no database, web and PWA first), Process (stateful and multi-step journeys as BPMN on the Horus Process Engine with Rule Engine decisions) and System (domain services that own state, the Ledger as sub-ledger, and core and rail adapters). A BFF calls Process for anything stateful or multi-step. It calls System directly only for queries and single-domain interactive steps. Process calls System only, and System never calls up. Rules T-01 to T-10 in section 1.1 of the architecture overview are part of this decision.

Named as the product owner's direction of 26 Nov 2026: the four layers with an explicit Process layer (D-001), journeys on the Process Engine, payments first, as the proof of Horus BPM (D-017), and web and PWA as the first channels (D-028).

### Decided points (product owner, 26 Nov 2026)
- **One BFF per channel, REST (D-016).** The MVP has a customer web and PWA BFF and a back-office BFF. No GraphQL gateway. Refined on 27 Nov 2026 by D-049 and [ADR-0005](0005-service-catalogue.md): a channel keeps one shell BFF and may split an isolated journey into its own BFF; payments run in `payments-bff`.
- **One process service per business area (D-018).** For the MVP a single `payment-process` holds all payment families.
- **Edge (D-019).** Spring Cloud Gateway as the HORUS product `platform/edge-gateway`, routes as Helm values.
- **Event-driven first (D-020).** Every state-changing command is asynchronous: the response is `202 Accepted` with a status resource, and the outcome arrives as events and a push to the channel. Synchronous calls are limited to queries and short interactive steps (login, step-up challenge). This inverts the earlier rule that a command returned `201` within a sync budget. The retry rule (one owner per hop) and the rule that no network call runs inside an open transaction stay.
- **Token exchange (D-021).** RFC 8693 at the BFF, cached per user and audience.
- **Downward calls only (D-022).** Sideways calls go through events or the Process layer. System never calls up.
- **Login (D-026).** Login and step-up live in BFF step state, with no money and under 15 minutes. The step-up decision is a Rule Engine rule inside IAM. There is no Process Engine instance per login. A payment awaiting step-up waits for a message.
- **Events (D-031).** One topic per product, owned by its producer; CloudEvents envelope, schema registry with compatibility rules (a new topic version only on a breaking change), AsyncAPI contracts beside OpenAPI, partition key `tenantId:aggregateId`, transactional outbox.
- **Infrastructure principle.** Use widespread infrastructure, Kafka, Redis and PostgreSQL, so HORUS is compatible with what banks already run. The key-value store is Redis-protocol compatible; the bank chooses Redis or Valkey, and the demo uses Redis (D-027). The permissive-licence rule applies to code dependencies HORUS ships, not to infrastructure the bank operates.
- **Own repository (D-025).** The digital-bank layers, `experience/`, `process/`, `adapters/`, `channels/`, domain services of the digital bank, `libs/`, `platform/edge-gateway` and `deploy/`, live in this repository. Ledger, Customer, IAM and Notification keep their own release line and are consumed as versioned images and packages (recommended; layout and reasons in the architecture overview, section 7).

## Options considered
1. **Four layers with an explicit Process layer (chosen).** This matches the product owner's direction and the API-led layering banks already know (Experience, Process, System). It makes Horus BPM a visible, testable layer with its own call rules, routes and token audiences. Process services deploy and code like System services (own schema with engine tables, hexagonal, outbox), so there is no new runtime model. Costs: every payment passes one more service, adding about 20 ms p99 to the first response, and the Process database needs its own PostgreSQL with partitioned history at scale.
2. **Three tiers with journey services inside the system tier (the previous proposal).** The same deployables, but the layer the product must prove is invisible in the architecture. Single-domain flows would stay outside the engine, and the product owner rejected it.
3. **Process logic in BFFs and domain services, no orchestration layer.** The fewest deployables. But BFFs cannot hold waiting state, domain services would call each other sideways, and nothing would prove Horus BPM.
4. **A stateless process layer (composition only, as in many API-led deployments).** Simpler to scale, but it has no compensation, no human tasks, no wait states and no decision log, which are what bank payments need.

5. **Event-driven first or synchronous with `202` for waits only.** The earlier proposal returned `201` when a command finished inside a sync budget. It gives the simplest client, but two response shapes for one command and a sync path that holds a thread through three layers. The product owner chose event-driven first: one shape (`202` plus a status resource), outcome by events.
6. **Where the digital-bank code lives.** (a) New top-level folders in the repository of the platform products: one repository, but it then mixes product code with unrelated work. (b) A separate repository (chosen): the digital bank is a product repository like `horus-Agentic-BPM`. Cost: two repositories, versioned consumption of the platform products, and a second CI.

## Consequences
- Easier: one call direction to review and to check in ArchUnit and route configuration. A BFF with no database cannot exhaust a connection pool. Every payment can be audited, compensated and traced by `uetr` in the cockpit.
- Harder: more deployables. The Process database is the capacity hotspot (ADR-0003 consequences). Token exchange must be cached or Keycloak becomes the bottleneck. Only one layer may retry a hop. Under the MAS Technology Risk Management Guidelines the Process layer is a critical system with a four-hour annual unplanned downtime budget [VERIFY].
- Obligations if accepted:
  - Create the folders `experience/`, `process/`, `services/`, `adapters/`, `channels/`, `libs/`, `platform/`, `deploy/` (D-025).
  - Create `platform/edge-gateway` (D-019).
  - Add templates for the kinds `bff`, `process`, `domain`, `edge` and `adapter` (D-024).
  - Build one thin payment through all four layers first (the POC walking skeleton), with one ArchUnit layer rule, before the other payment slices.
