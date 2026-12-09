# ADR-0003: One configurable payment process, variations in the Rule Engine

- Status: Accepted for the MVP scope and the single `payment-order` definition (D-036, product owner, 26 Nov 2026). Proposed for the four-family split after the MVP. Composition, contracts, versioning and bank adaptation are refined by [ADR-0007](0007-reusable-payment-subprocesses-and-bank-adaptation.md). The single Payment Order contract for every payment method, with payment types as profile codes and methods as plug-ins, is [ADR-0009](0009-one-payment-order-variation-by-configuration.md) (D-084, 9 Dec 2026)
- Date: 2026-11-26
- Deciders: product owner (decides), architecture (proposes)
- Scope: `process/payment-process`, `services/payments`, rail adapters

## Context
The product owner's direction of 26 Nov 2026 covers payments. Design the microservices to a common payment command standard following BIAN. Standardise the process so it applies to many payment types. Resolve the variations in the Rule Engine, and make the process configurable for new variations. The MVP, narrowed by the product owner on 26 Nov 2026, demos three use cases: Internal Funds Transfer (the POC), Proxy Payment through PayNow and FAST, and Bill Payment. The MEPS+ two-approver journey, FAST failure paths beyond the happy and compensation cases, inbound sanctions journeys and cross-border move after the MVP.

The banking content is in [payments-singapore.md](../architecture/payments-singapore.md): the canonical process `payment-order` with ten stages plus compensation, thirteen payment types in the variation matrix, and the rule sets `pay-rail-selection`, `pay-limits`, `pay-cooling-off`, `pay-step-up`, `pay-notification`, `pay-screening`, `pay-scam-signals`, `pay-fee-fx`, `pay-cutoff-value-date`, `pay-approval-matrix` and `pay-return-handling`. Architecture detail is in the [architecture overview](../architecture/overview.md) section 3. The forces are these. A payment type written as code makes every new bank or scheme a release. One giant definition with a gateway per type is unreadable and untestable. Per-type definitions duplicate compensation and controls, and those copies drift.

## Decision
Every payment runs as an instance of a BPMN definition in `payment-process`. The ten stages of `payment-order` are written once as reusable stage sub-processes. **For the MVP there is one definition, `payment-order`, the single outbound credit transfer family, and it covers internal transfer, proxy payment and bill payment (D-036, decided by the product owner, 26 Nov 2026).** The split into `payment-order-batch`, `payment-order-mandate` and `payment-order-inbound` is decided when batch, mandate or inbound types arrive; because the stages are already sub-processes, that split needs no rewrite of the stages. Each variation point is resolved at its stage by the named Rule Engine rule set, and the rule set version is written to the decision log. A payment type is a versioned configuration record in `payments`, changed through maker-checker, that names its family definition and pinned version, its rule sets and its parameters. Adding a type to an existing family is therefore configuration, not code. Services follow the BIAN service domains. Payment Initiation is the Process command API. Payment Order and Payment Execution are modules of `payments`. Payment Rail Operations are one adapter per rail family. Position Keeping is the Ledger (ADR-0004). Fraud and compliance are rule sets plus provider adapters. ISO 20022 is the canonical internal shape: pain.001 for initiation, pacs.008 for execution, pacs.002, pacs.028 and pacs.004 for status, enquiry and return, and camt.054 and camt.053 for notifications and statements. The channel REST API stays simple.

## Options considered
1. **Shared stage sub-processes, family definitions over them, rule sets per variation point, types as configuration (chosen in form; one family for the MVP, four as the later target).** Each stage and its compensation is written and tested once. Families differ only where the shape differs: batch fan-out, mandate checks, inbound credits with no reserve. A new type is a record plus rule rows through maker-checker, and a limit change takes effect without a deploy. Cost: four definitions to version together, and a payment-type read model in `payment-process` fed by events.
2. **One definition, `payment-order`, for all thirteen types .** It is the simplest statement of "one process", but batch, mandate and inbound paths then sit behind gateways in every instance. The diagram stops reading as a payment and every change touches every type. For the three MVP types, which are all single outbound credit transfers, this cost does not arise, so the MVP uses one definition. It is not extended to batch, mandate or inbound types.
3. **One definition per payment type.** Each is easy to read, but thirteen copies of screening, reserve and compensation drift, and every new type means new BPMN and a deploy.
4. **Hand-written orchestration in `payments`, rules called from code.** It is the fastest to write for one type, but it proves nothing about Horus BPM. Compensation, timers, human tasks and the audit trail get rebuilt by hand, and the cockpit sees nothing.
5. **ISO 20022 shapes at the channel API as well.** One model end to end, but scheme detail leaks into the PWA and partner contracts, and every scheme profile change becomes a channel change (D-040).

## Consequences
- Easier:
  - A new Singapore type (for example FAST by account) is activated with no build.
  - A different market's rails need new rail adapters and rule rows, with the same stages. _Amended by ADR-0008 (8 Dec 2026): a different bank's payment hub needs a new hub adapter; a different market needs new rule rows and service levels._
  - Every decision ("why this rail, why step-up, why held") is in the decision log with its version.
  - One `uetr` traces the payment across all layers.
- Harder:
  - Every payment, instant ones included, is an instance (D-043). At scale this needs its own PostgreSQL, daily partitions, archiving, and a history level per payment type (`audit` for straight-through types). Per-definition history levels must be confirmed in the Process Engine [VERIFY].
  - Stage sub-processes become a versioned internal contract between families.
  - The `payments` aggregate must emit the `payments.order.*.v1` events in stage order from the decisions each step call carries.
- Obligations if accepted:
  - Architecture writes the `payments` and `payment-process` designs with the DDL in section 3.3 of the architecture overview.
  - The banking domain expert turns the rule sets into rule cards (`PAY-R-*`).
  - The backend engineer builds the shared stage sub-processes and the FAST simulator profile.
  - QA owns the failure-path and configuration-not-code checks.
  - The product owner deferred the production-proof criteria (D-041) to post-MVP planning (D-011).
