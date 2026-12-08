# ADR-0005: Service catalogue: six services for the POC, ten for the MVP, journey BFFs by rule

- Status: Accepted (product owner, 27 Nov 2026; D-049 to D-051, PR #43); amended by [ADR-0008](0008-channel-stops-at-payment-hub.md) (D-076, 8 Dec 2026): `payment-hub-adapter` replaces `rail-fast` in the MVP list; `rail-giro`, `rail-meps` and `reconciliation` leave the later list; `ledger` is paused, under review (D-077).
- Date: 2026-11-26, accepted 2026-11-27
- Deciders: product owner (decides), architecture (proposes)
- Scope: every deployable of HORUS Digital Bank

## Context
The product owner asked for the exact number of microservices before the build starts. ADR-0001 fixes four layers, D-035 fixes the payment granularity (`payment-process`, `payments` with order and execution as modules, Ledger, reconciliation, one adapter per rail and per core family), and overview section 6 listed candidates without saying which stage needs them. The POC must run in 2 team days and the MVP in about 11 (D-015), so each extra deployable costs a chart, a pipeline, a contract and a database. Overview section 7 expected the Ledger, Customer, IAM and Notification from the platform release line, but those products have documents and no code. The build skeleton for issue #6 already scaffolds `customer-bff`, `payment-process`, `payments` and `ledger` in this repository.

The proposal had five POC and nine MVP services with one customer BFF. Reviewing it on 27 Nov 2026, the product owner asked to isolate money movement from the rest of the customer channel: a separate `payments-bff`, named so the next journey split follows the same pattern. Detail: [service-catalogue.md](../architecture/service-catalogue.md), section 2.2.1 for the split.

## Decision
The POC runs six services: `edge-gateway`, `customer-bff`, `payments-bff`, `payment-process`, `payments`, `ledger`. The MVP adds four: `backoffice-bff`, `iam`, `customer`, `rail-fast`, ten in total. Seven later services are named but not committed (D-013): `notification`, `reconciliation`, the first real `core-<family>` adapter, `rail-giro`, `rail-meps`, a screening adapter and `onboarding-process`. The engines, the cockpit, the web bundles, the mock servers, the libraries and the infrastructure are not services. `ledger`, `customer` and `iam` are built in this repository, as folders that can move to their own repository later (D-050). `notification` and `reconciliation` come after the MVP (D-051).

A channel has one shell BFF, `<channel>-bff`, and one BFF per isolated journey, `<journey>-bff` (D-049).

### Journey BFF split criteria
A journey gets its own BFF only if it meets at least one of these:
1. it moves money or changes what money can move (limits, payment controls);
2. it needs a higher assurance level than the shell (transaction step-up, signing);
3. it has a load or availability profile that must not affect sign-in and Home (salary-day payment peaks).

A journey BFF must then obey all of these:
1. It is named `<journey>-bff` and owns the edge prefix `/v1/<journey>/**`; the shell owns every other `/v1/**` path and serves the bundle. Two BFFs never share a prefix.
2. It never calls another BFF, and no BFF calls it. Data it shares with the shell travels as System events; the shell shows it from a projection in Redis, fed by those events and rebuilt from a System query on a miss.
3. It reads the one session in Redis through a read-only ACL and validates the token in it on every request; the shell is the only writer of the session. Journey step state (for example payment step-up) is written and read only by the journey BFF, under its own key prefix.
4. It has its own bulkheads: deployment and autoscaling, edge route and rate limit, client pools and circuit breakers per downstream, Kafka consumer group.
5. It has its own audience, scope set and `api/openapi.yaml` contract; the shell carries no scope of the journey.

`payments-bff` meets criteria 1 to 3. `accounts-bff` and `payees-bff` meet none and are not created.

## Options considered
1. **Ten services by the MVP, with a payments journey BFF (chosen).** Splits only where data, security zone, assurance level or release cadence differ, and isolates money movement in the channel. Costs: ten charts and contracts; a shared Redis session with a single writer; a Home projection instead of a direct read.
2. **Nine services, one BFF for the whole customer channel (the first proposal).** One fewer deployable and no projection, but a payment peak or a payment-screen bug can take down sign-in and Home, and money scopes sit beside browsing scopes. The product owner chose isolation.
3. **Fewer: six for the MVP (fold `customer` into `payments`, `iam` into Keycloak with a custom authenticator, `rail-fast` into `payments`).** Fewer deployables. But payees bring personal data into the money service, a Keycloak authenticator that binds amount and payee is custom Keycloak code to maintain across upgrades, and the rail adapter loses its own network zone and certification cycle, against D-035.
4. **More: fifteen for the MVP (add `notification`, `reconciliation`, `limits`, `payment-config`, `biller`).** Closer to the long-term picture. But no MVP feature needs `notification` or `reconciliation`, and `limits`, `payment-config` and `biller` split one transaction into a saga.
5. **Consume Ledger, Customer and IAM as platform images (overview section 7).** Keeps one release line per platform product. Not possible now: those products have no code, so the POC would wait for them.
6. **Journey BFFs that call the shell for the session or Home data.** No shared Redis, but the journey then depends on the shell at runtime, which removes the isolation the split exists for.

## Consequences
- Easier: one list that the plan, the board, the compose file, the charts and the contracts all follow; a fixed count for estimates; a rule that decides the next journey BFF without a new debate.
- Harder: `ledger`, `customer` and `iam` here diverge from the platform product designs in the program repository until one of them is chosen as the source. Redis becomes a shared dependency of both customer BFFs, protected by ACL users and a single writer per key prefix. BFFs now consume events for projections as well as for push (T-06 is amended accordingly).
- Obligations:
  - Scaffold `edge-gateway` (kind `edge`) and `payments-bff` (kind `bff`) in the POC; the build skeleton has neither yet. The `edge` and `adapter` kinds are tracked as a POC setup issue.
  - Scaffold `backoffice-bff`, `iam`, `customer` and `rail-fast` at the start of the MVP build.
  - Configure Redis ACL users per BFF and the edge prefix routes in the Helm values.
  - Add `payments.order.completed.v1` and `payments.order.failed.v1` to the event list in overview section 3.4.
