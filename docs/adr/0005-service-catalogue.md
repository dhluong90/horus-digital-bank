# ADR-0005: Service catalogue: five services for the POC, nine for the MVP

- Status: Proposed
- Date: 2026-11-26
- Deciders: product owner (decides), architecture (proposes)
- Scope: every deployable of HORUS Digital Bank

## Context
The product owner asked for the exact number of microservices before the build starts. ADR-0001 fixes four layers, D-035 fixes the payment granularity (`payment-process`, `payments` with order and execution as modules, Ledger, reconciliation, one adapter per rail and per core family), and overview section 6 lists candidates without saying which stage needs them. The POC must run in 2 team days and the MVP in about 11 (D-015), so each extra deployable costs a chart, a pipeline, a contract and a database. Overview section 7 expects the Ledger, Customer, IAM and Notification from the platform release line, but those products have documents and no code. The build skeleton for issue #6 already scaffolds `customer-bff`, `payment-process`, `payments` and `ledger` in this repository. Detail: [service-catalogue.md](../architecture/service-catalogue.md).

## Decision (proposed)
The POC runs five services: `edge-gateway`, `customer-bff`, `payment-process`, `payments`, `ledger`. The MVP adds four: `backoffice-bff`, `iam`, `customer`, `rail-fast`, nine in total. Seven later services are named but not committed (D-013): `notification`, `reconciliation`, the first real `core-<family>` adapter, `rail-giro`, `rail-meps`, a screening adapter and `onboarding-process`. The engines, the cockpit, the web bundles, the mock servers, the libraries and the infrastructure are not services. `ledger`, `customer` and `iam` are built in this repository, as folders that can move to their own repository later.

## Options considered
1. **Nine services by the MVP, splits only where data, security zone or release cadence differ (chosen).** Every split in the catalogue section 4 has a reason; every rejected split in section 4.1 has one too. Costs: nine charts and contracts; `customer` and `iam` are small in the MVP.
2. **Fewer: six for the MVP (fold `customer` into `payments`, `iam` into Keycloak with a custom authenticator, `rail-fast` into `payments`).** Fewer deployables. But payees bring personal data into the money service, a Keycloak authenticator that binds amount and payee is custom Keycloak code to maintain across upgrades, and the rail adapter loses its own network zone and certification cycle, against D-035.
3. **More: fourteen for the MVP (add `notification`, `reconciliation`, `limits`, `payment-config`, `biller`).** Closer to the long-term picture. But no MVP feature needs `notification` or `reconciliation`, and `limits`, `payment-config` and `biller` split one transaction into a saga. Each adds a day of plumbing the 11-day plan does not have.
4. **Consume Ledger, Customer and IAM as platform images (overview section 7).** Keeps one release line per platform product. Not possible now: those products have no code, so the POC would wait for them.

## Consequences
- Easier: one list that the plan, the board, the compose file, the charts and the contracts all follow; a fixed count for estimates.
- Harder: `ledger`, `customer` and `iam` here diverge from the platform product designs in the program repository until one of them is chosen as the source; the platform design documents must be reconciled or marked as superseded for the digital bank.
- Obligations if accepted:
  - Record the decision in `docs/decisions.md`; update overview sections 6 and 7 to point to the catalogue.
  - Scaffold `edge-gateway` (kind `edge`) in the POC; the build skeleton has no edge yet.
  - Scaffold `backoffice-bff`, `iam`, `customer` and `rail-fast` at the start of the MVP build.
  - Add `payments.order.completed.v1` and `payments.order.failed.v1` to the event list in overview section 3.4.
