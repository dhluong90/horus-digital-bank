# ADR-0006: API design principles and contract testing

- Status: Accepted (product owner, 27 Nov 2026; D-052 to D-055, PR #43)
- Date: 2026-11-26, accepted 2026-11-27
- Deciders: product owner (decides), architecture (proposes)
- Scope: every OpenAPI and AsyncAPI contract and every contract test of HORUS Digital Bank

## Context
Ten services (ADR-0005) talk over HTTP across four layers and over Kafka. The layer rules T-01 to T-10, event-driven first (D-020), the event standard (D-031), the acceptance layer with Swagger Request Validator (D-032), the mock stack with WireMock (D-033) and the API style for payment initiation (D-040) are decided, but not the rules for a single contract or how a breaking change is caught. Fast mode keeps one slim Java leg per pull request. Detail: [api-design-principles.md](../architecture/api-design-principles.md).

## Decision
Every contract follows principles AP-01 to AP-25, checked by the Spectral ruleset `api/.spectral.yaml`, ArchUnit and shared test kits. Breaking changes are caught per pull request by `api/check-contracts.sh` (Spectral, oasdiff, AsyncAPI validate and diff), in a CI job that runs only when a contract changes. Providers verify themselves against their OpenAPI with Swagger Request Validator. Consumer-driven HTTP and event contracts use Spring Cloud Contract. Money is `{ currency, amountMinor }`, the major version is in the URL, and event schemas are registered with `FULL_TRANSITIVE` compatibility from the MVP.

## Options considered
1. **Consumer-driven contracts: Spring Cloud Contract (chosen) or Pact.** Spring Cloud Contract fits one Java reactor: the provider build generates its own tests and WireMock stubs (D-033), there is no broker to run, and Kafka message contracts are built in. Pact is polyglot and its broker gives `can-i-deploy` across repositories, but it needs a broker, its JVM provider tests are written by hand, and every consumer here is Java in one repository. Revisit when a consumer outside this repository or a non-JVM consumer appears.
2. **Versioning: major in the URL (chosen) or in a header or media type.** The URL is visible to the edge, logs, network policies, the service worker and every existing path (`/v1`). A header keeps URLs stable but hides the version from everything that only sees paths, and breaks HTTP caches unless `Vary` is right everywhere.
3. **Money: integer minor units (chosen) or a decimal string.** Minor units match the acceptance criteria (`20000` = SGD 200.00), the ledger and BigInt formatting in the PWA, and cannot carry too many decimals. A decimal string (`"200.00"`) matches ISO 20022 and reads well, but every client must parse and validate the scale, and two encodings would appear in one system. ISO decimals stay inside rail adapters (D-040).
4. **Breaking-change detection: oasdiff per pull request (chosen) or review only.** oasdiff 1.41 applies 363 error-level breaking-change checks (`oasdiff checks changelog`) and runs in seconds; review misses renamed enum values and narrowed patterns. For events the AsyncAPI CLI leaves payload changes unclassified, so `api/event-compat.mjs` applies the additive-only rule to its output.
5. **Schema registry: Apicurio Registry (chosen) or Confluent Schema Registry.** Both speak the same client API. Apicurio is Apache 2.0 and runs in the demo stack without a licence question; Confluent's registry is the most common in banks but under the Confluent Community Licence. The client code is the same, so a bank may run either (D-012).
6. **Asynchronous commands: `202` with a status resource for every journey (decided, D-020).** Restated here because the contract rules (AP-07) depend on it.

## Consequences
- Easier: a breaking change fails before merge; generated clients match the contract; one error shape and one money shape everywhere.
- Harder: every service writes contracts and Spring Cloud Contract files for its consumers; the ruleset blocks JSON `number` everywhere, so rates are strings.
- Obligations if accepted:
  - Add the shared idempotency, problem-details, correlation and tolerant-reader defaults to `common-web` with their tests (AP-08, AP-10, AP-15, AP-05).
  - Write `libs/adapter-sdk/api/core-adapter.yaml` with the first mock-core operation, and `rail-adapter.yaml` at the start of the MVP.
  - Add Apicurio Registry to the compose stack at the start of the MVP.
  - Confirm the Spring Cloud release train for Spring Boot 4.1 on first use.
