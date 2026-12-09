# HORUS Digital Bank

A digital banking channel for a licensed bank, decoupled from the bank's core and payment hub. The bank keeps its core as the book of record and its payment hub for scheme connectivity, settlement and GL posting. HORUS adds the channels, the customer's payment orders and controls, and the payment processes, and talks to the core and the hub through one anti-corruption layer (ACL) each, `core-acl` and `payment-hub-acl` ([ADR-0008](docs/adr/0008-channel-stops-at-payment-hub.md)).

## What it is

- **Four layers.** Edge (thin gateway), Experience (one BFF per channel, web and PWA first), Process (stateful journeys as BPMN on the HORUS Process Engine, decisions in the HORUS Rule Engine) and System (domain services and the two ACLs, `core-acl` and `payment-hub-acl`; the Ledger leaves the digital bank by D-080, and `services/ledger` stays only as the POC path until `core-acl` replaces it). Calls go downward only.
- **One configurable payment process.** Every payment runs the same `payment-order` process. Differences between payment types are rule sets, changed by bank staff under maker-checker with no release.
- **Singapore payments first.** The MVP covers an own-account transfer, PayNow over FAST, and bill payment, on the `simulated` backends of the two ACLs (a stateful test core and payment hub, with PayNow lookup) and a mock biller registry. The demo bank is Harbour Bank.
- **Decoupled from the core and the hub.** Payments go to the bank's payment hub through `payment-hub-acl`; balances and earmarks come from the core through `core-acl`. Each ACL speaks the HORUS contract inside and has one backend per bank system outside (`simulated` for dev, tests and demos; for example `t24` or `aci` when a bank arrives). A different core or hub means a different backend, not a different process.

```mermaid
flowchart LR
  APP["PWA"]:::client --> E["Edge"]:::host
  E --> X["Experience<br/>BFF per channel"]:::host
  X --> P["Process<br/>payment-order, rules"]:::engine
  P --> S["System<br/>payments, customer, iam"]:::host
  S --> C["core-acl"]:::external
  C --> CORE["Bank core<br/>book of record"]:::external
  S --> H["payment-hub-acl"]:::external
  H --> HUB["Bank payment hub<br/>schemes, settlement, GL"]:::external
  classDef client fill:#E3F2FD,stroke:#1565C0,color:#16231F
  classDef host fill:#E8F5E9,stroke:#2E7D32,color:#16231F
  classDef engine fill:#E0F2F1,stroke:#00796B,stroke-width:2px,color:#16231F
  classDef external fill:#F3E5F5,stroke:#6A1B9A,color:#16231F
```

## Architecture

![Microservices architecture, MVP](docs/architecture/diagrams/microservices-mvp.svg)

Ten MVP services in four layers: edge, BFFs, the payment process, and the domain services and ACLs. Each stateful service has its own PostgreSQL database; events go through Kafka. Details: [architecture overview](docs/architecture/overview.md) and [service catalogue](docs/architecture/service-catalogue.md).

## Status

Planning, with the POC skeleton in place: the build, CI and a local stack that starts with one command. Features arrive per the [roadmap](docs/roadmap.md).

## Quick start

Needs JDK 25, Maven 3.9, Docker with Compose v2, Node 22, `curl` and `jq`.

```bash
git clone https://github.com/dhluong90/horus-digital-bank.git && cd horus-digital-bank
make demo
```

`make demo` installs the HORUS Process Engine and Rule Engine from their public release (no credentials), builds the jars, starts PostgreSQL, Redis, Kafka (KRaft), Keycloak (realm `horus-bank`, user `satish` with password `Satish-demo-1`, demo only), the mock core and six services, waits until every container is healthy, then signs in as Satish and makes thin calls through the layers from the edge. Expected output ends with:

```
OK: edge-gateway -> payments-bff -> payment-process -> payments -> ledger -> core-mock
OK: edge-gateway -> customer-bff -> ledger -> core-mock
OK: /process/v1/ping is 404 at the edge
```

The scripted demo is in [docs/demo/POC-DEMO.md](docs/demo/POC-DEMO.md).

`tools/smoke.sh` and the milestone scripts (`tools/demo-m0.sh`) do not start the stack; they call a stack that is already running. `make demo` starts it and runs the smoke calls, then run `tools/demo-m0.sh`. CI does the same on a fresh runner in `.github/workflows/demo.yml` for pull requests that touch payments, the payment process, adapters, profiles or `deploy/`, and keeps the logs as the `demo-logs` artifact. A new milestone adds its script to `DEMO_SCRIPTS` in that file; a manual run takes the script name (Actions, demo, Run workflow).

The demo credentials (Satish's password, the service client secrets), Keycloak in `start-dev` mode and the payment-hub-acl simulator control API (`/hub/v1/simulator/*`) exist for the compose stack only. They are not production settings and must not be reused in a customer environment.

| Command | What it does |
|---|---|
| `make build` | Compiles and runs every unit test (`mvn verify`) |
| `make test` | `make build` plus the mock core tests |
| `make demo` | Builds the jars and the PWA bundle, starts the stack, waits for healthy, runs the smoke calls |
| `make demo-reset` | Drops every volume and starts again from the seed data |
| `make e2e` | Runs the PWA's Playwright suite against the running stack |
| `make down` | Stops the stack (`docker compose -f deploy/compose.yml down -v` also drops the data) |
| `make ci` | Runs the CI checks (build, tests, compose, contract gate) on this machine |

Only the edge (`http://localhost:8080`, PWA and API on one origin) and Keycloak (`http://localhost:8180`, the issuer URL that tokens carry) publish a port. Every `/v1` call needs a bearer token or the `hb_session` cookie except `POST /v1/sessions`; the PWA files and health probes are open. `/v1/payments/**` goes to `payments-bff`, the rest of `/v1/**` to `customer-bff`; everything else is 404. The edge limits each caller to 10 commands and 60 queries a minute. Every service answers `/actuator/health` inside the compose network.

### Layout of the skeleton

| Path | Holds |
|---|---|
| `libs/horus-commons` | BOM, `common-money`, `common-archrules` (one version, D-034) |
| `platform/edge-gateway` | Spring Cloud Gateway: path routing, rate limit, correlation id (not hexagonal, D-019) |
| `experience/customer-bff`, `experience/payments-bff`, `process/payment-process`, `services/payments`, `services/ledger` | Hexagonal services (ADR-0002), each with a health endpoint. The three database services have their own schema and an empty Flyway baseline; the two BFFs keep session and step state in the same Redis and never call each other |
| `libs/adapter-sdk/mock-servers/core` | Mock bank core, Node 22, no dependencies, seeded with the demo accounts; becomes the `simulated` backend of `core-acl` (D-079) |
| `deploy/` | `compose.yml`, `Dockerfile.service`, database init script |
| `tools/new-service.sh` | `tools/new-service.sh <domain\|process\|bff\|edge\|adapter> <name> [--downstream name:/path]` scaffolds a service |
| `tools/install-engines.sh` | Installs the engines into `~/.m2` |

### The Horus engines

The Process Engine and Rule Engine (`io.github.dhluong90.bpm` 1.0.0, project `dhluong90/horus-Agentic-BPM`) are published as jars and poms attached to the GitHub release `v1.0.0`, not to a Maven registry. `tools/install-engines.sh` downloads them into the local Maven repository; CI and `make` run it first. Only `payment-process` depends on them (`process-engine-spring-boot-starter`, `rule-engine-spring-boot-starter`).

### Maven download transport

`.mvn/maven.config` sets `-Dmaven.resolver.transport=wagon`. The `spring-cloud-contract-maven-plugin` bundles its own copy of the Maven resolver HTTP transport. Once that plugin loads, Maven picks the bundled transport for downloads and stops with `ClassCastException: BasicAuthCache cannot be cast to AuthCache`. The plugin does not bundle the wagon transport, so Maven keeps its own. The crash only appears when an artifact must be downloaded: a warm `~/.m2` hides it, an empty one (as in CI) shows it.

### Demo passwords

Compose uses demo passwords for a laptop. Set `POSTGRES_PASSWORD` and `SERVICE_DB_PASSWORD` in a git-ignored `.env` file to change them. No secret is committed.

## Documents

| Document | What it answers |
|---|---|
| [docs/roadmap.md](docs/roadmap.md) | What the POC and MVP contain, the demos, the day-based plan, the gates and the kill criteria |
| [docs/features.md](docs/features.md) | The 25 features DBK-F-001 to 025, with stage, layers, rule sets and acceptance criteria |
| [docs/business-flows.md](docs/business-flows.md) | The three payment use cases step by step, with postings, rule cards and demo seed data |
| [docs/architecture/overview.md](docs/architecture/overview.md) | Layers, call rules, the payment process, the hub boundary, the ACLs, channels, stack, repository layout |
| [docs/architecture/payments-singapore.md](docs/architecture/payments-singapore.md) | Singapore schemes, regulatory notes, variation matrix; posting scheme kept as reference for a later Payment Hub accelerator |
| [docs/adr/](docs/adr/) | Architecture decision records ADR-0001 to ADR-0008 |
| [docs/decisions.md](docs/decisions.md) | Decision log D-001 onward |
| [design/directions/README.md](design/directions/README.md) | Three visual directions for the customer app |

## Contributing

See [CONTRIBUTING.md](CONTRIBUTING.md).

## Licence

Proprietary. All rights reserved.
