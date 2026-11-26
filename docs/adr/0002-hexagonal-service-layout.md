# ADR-0002: Hexagonal package layout and ArchUnit rules for every service

- Status: Accepted for the points the product owner decided on 26 Nov 2026 (persistence, shared libraries, scaffold kinds, templates, acceptance tests, mocks; listed under "Decided points"). Proposed for the hexagonal layout and rules HEX-01 to HEX-10 until the architecture gate accepts them
- Date: 2026-11-26
- Deciders: product owner (decides), architecture (proposes)
- Scope: all domain, process and BFF services; not the edge gateway

## Context
The platform products Ledger and Customer use Spring Modulith modules with `api`, `domain`, `application` and `infrastructure` packages. The product owner's reference design fixes a different, stricter hexagonal layout with an ArchUnit rule list, and he wants it for every service of the digital bank. This repository has no code yet, so the layout is free to choose now. Detail: [architecture overview](../architecture/overview.md) section 6.

## Decision (proposed)
Every service uses the reference layout under `com.horus.bap.<product>` (or `com.horus.bap.<product>.<context>` with `shared` and `config` for multi-context services): `adapter.in.web`, `adapter.in.events`, `adapter.in.scheduler`, `adapter.out.<system>` (one package per downstream), `adapter.out.{persistence,kafka,redis,kms}`, `application.port.in`, `application.service`, `application.port.out`, `domain.{model,policy,error}` and `config`. ArchUnit rules HEX-01 to HEX-10 are enforced from a shared test package `libs/common-archrules`. HORUS adds three things to the reference: tenant context as a port with no tenant id taken from a web DTO (HEX-07); engine adapters `adapter.in.process`, `adapter.out.process` and `adapter.out.rules`, with maker-checker reached only through `ApprovalPort` and decisions through `DecisionPort` (HEX-08); and `Money` and `TenantId` from `common-money` and `common-tenancy` as the only non-JDK types the domain may use (HEX-01, HEX-09). The edge gateway is a thin edge with `filter`, `ratelimit`, `resilience` and `rollout` packages; it is not hexagonal and uses no shared libraries.

### Decided points (product owner, 26 Nov 2026)
- **Persistence rule (D-030).** `JdbcClient` plus Flyway is the standard for every service that moves money: Ledger, Payments and `payment-process`. CRUD services without money (Customer, back-office configuration, Notification content) may use JPA inside their `adapter.out.persistence` if the team prefers. Flyway is mandatory everywhere. JPA stays the most common choice and is not deprecated; it is unsuited to money paths, where explicit SQL, explicit locks and explicit batching matter. HEX-01 still keeps JPA types out of `domain`.
- **Shared libraries (D-034).** One `horus-commons` multi-module project with a single version and a BOM. Small jars inside: `common-money`, `common-tenancy`, `common-security` (including the crypto envelope), `common-web`, `common-events`, `common-audit`, `common-archrules`; more are added as needed. No catch-all `common-utils`. `common-money` depends on the JDK only and is the sole non-JDK dependency allowed in domain code. The Rule Engine replaces the reference deck's policy engine. This replaces `libs/common-archrules` as a stand-alone library in the text above.
- **Templates, not a shared starter (D-023).** Templates plus small libraries plus `common-archrules`; no `common-hexagon` base-class starter (option 4 rejected).
- **Scaffold kinds (D-024).** The scaffold script takes a kind argument: `domain`, `process`, `bff`, `edge`, `adapter`.
- **Baseline (D-029).** Java 25 runtime and toolchain for services, libraries at `release 21`, Spring Boot 4.2.x (D-056). .
- **Acceptance tests (D-032, from the MVP).** Cucumber, Rest Assured and Swagger Request Validator at level 3 with scenarios tagged by rule-card id, Serenity report and generated `TEST-PLAN.md`. JUnit for levels 1 and 2, fakes over mocks for ports. The POC has no Cucumber.
- **Mocks (D-033).** WireMock in CI; one zero-dependency Node 22 mock server per external system in `libs/adapter-sdk`, with a control API and seed.
- **Location.** All of this lives in the new HORUS Digital Bank repository (D-025); the platform products adopt `horus-commons` by version, not by source path.

## Options considered
1. The reference layout plus the three HORUS additions, enforced by ArchUnit (chosen). One layout across domain, journey and BFF services, and the layout the product owner already uses on engagements. Cost: the platform products' own layouts differ until they adopt it.
2. Keep Modulith `api`, `domain`, `application`, `infrastructure` per module. No document edits, but `infrastructure` mixes inbound and outbound adapters, the rule "adapter.in calls only port.in" cannot be written, and it differs from the reference.
3. A Maven module per layer (`-domain`, `-application`, `-adapters`). The compiler enforces the domain rule, but there are three or four modules per service, slower builds, and the same rules still need ArchUnit for adapter isolation.
4. A shared `common-hexagon` framework starter with base classes. Less boilerplate, but every service upgrades in lockstep and gains a hidden extension point (D-023).
5. **Persistence: JPA everywhere, or `JdbcClient` everywhere, or by kind (chosen: by kind).** JPA everywhere is the common choice but hides locks, flush order and batching on money paths. `JdbcClient` everywhere is uniform but a poor fit for plain CRUD services. The rule splits on whether the service moves money.
6. **Shared libraries: one `common-utils` jar, or independent repositories per library, or a multi-module project with a BOM (chosen).** A catch-all jar attracts every helper and upgrades in lockstep. Independent repositories multiply releases. A multi-module project with one version and a BOM keeps small jars and one upgrade step.

## Consequences
- Easier: any engineer finds a use case, a port or an adapter in the same place in every service, and a forbidden dependency fails `mvn test`.
- Harder: more packages per service, and the Modulith `verify()` call is replaced or complemented by HEX-05.
- Obligations if accepted: the backend engineer builds `libs/common-archrules` and the scaffold script for each service kind (D-024); QA adds a negative fixture with a Spring import in `domain` and a web DTO tenant, which must fail HEX-01 and HEX-07.
